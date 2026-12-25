// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.host

import elkslop.debugger.DebugSession
import elkslop.debugger.DebugTarget
import elkslop.electron.Cartridge
import elkslop.electron.Disc
import elkslop.electron.ElectronClock
import elkslop.electron.ElectronKey
import elkslop.electron.ElectronMachine
import elkslop.electron.ElectronSnapshot
import elkslop.electron.UefTape
import elkslop.electron.UlaCassette
import elkslop.electron.UlaVideo
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Runs one Electron on a dedicated thread in real time.
 *
 * Only the emulation thread touches the machine. Other threads talk to it
 * through [post], and read video through [copyFrame]. With sound on, the
 * blocking audio device sets the pace (its sample clock is the master clock);
 * without sound, the thread sleeps to match emulated time to wall time. With
 * [fastTape] on, it runs flat out while the machine reads or records a tape, so software
 * still sees the real timing and can't tell.
 *
 * The cassette, discs, cartridges and printer stay when the machine is
 * switched off and on, or for another model; a model without the Plus 3 or
 * Plus 1 just doesn't see them. A disc inserted from a file is saved back to it
 * when the drive motor stops after writing, when it is ejected, and when the
 * emulator stops.
 *
 * [snapshot] saves the machine and its media for [restore] to carry on from,
 * as a save state.
 */
class Emulator(
    private var createMachine: () -> ElectronMachine,
    private val soundEnabled: Boolean,
    private val listener: Listener,
) {
    interface Listener {
        /** Called on the emulation thread after each completed frame. */
        fun frameReady(frameCount: Long)

        /** Called on the emulation thread when the machine stops on an error. */
        fun stopped(error: Throwable)

        /** Called on the emulation thread when the CAPS LK LED changes. */
        fun capsLockChanged(on: Boolean) {}

        /** Called on the emulation thread when the cassette motor starts or stops. */
        fun motorChanged(on: Boolean) {}

        /** Called on the emulation thread when the machine pauses or runs again, for any reason. */
        fun pausedChanged(paused: Boolean) {}

        /** Called on the emulation thread when the debugger stops the machine. */
        fun debuggerStopped() {}

        /** Called on the emulation thread when the disc drive motor starts or stops. */
        fun discMotorChanged(on: Boolean) {}

        /** Called on the emulation thread when a changed disc couldn't be written back to [file]; it stays in, unsaved. */
        fun discSaveFailed(drive: Int, file: File, error: IOException) {}

        /** Called on the emulation thread when the printer file can't be written; printing stops. */
        fun printerFailed(file: File, error: IOException) {}
    }

    /** A disc in a drive, and the file it is saved to, if any. */
    private class Slot(val disc: Disc, var file: File?, var saved: Long)

    private val commands = ConcurrentLinkedQueue<(ElectronMachine) -> Unit>()
    private val frameLock = Any()
    private val published = IntArray(UlaVideo.WIDTH * UlaVideo.HEIGHT)
    private val typer = TextTyper()
    private val natural = NaturalKeyboard()
    private var tape: UefTape? = null
    private val slots = arrayOfNulls<Slot>(2)
    private val cartridges = arrayOfNulls<Cartridge>(2)
    private var printer: OutputStream? = null
    private var printerFile: File? = null
    private var machine = createMachine().also {
        attachMedia(it)
        it.reset()
    }
    private var thread: Thread? = null
    private var capsLockLed: Boolean? = null
    private var motorRunning = false
    private var discMotor = false

    /** Breakpoints, stepping and snapshots; only the emulation thread touches it. */
    private val debug = DebugSession({ machine.bus.peek(it) })

    /** The frame whose once-a-frame work (typing, keys) is done, so stopping mid-frame doesn't repeat it. */
    private var preparedFrame = -1L
    private var reportedPaused = false

    /** For the debugger window: its requests reach [debug] through the command queue. */
    val debugTarget: DebugTarget = debug.target(
        post = { block -> post { block() } },
        cpu = { machine.cpu },
        setPaused = { paused = it },
    )

    @Volatile private var running = false
    @Volatile var paused = false
    @Volatile var volume = 0.25f
    @Volatile var fastTape = false
    @Volatile var frameCount = 0L
        private set

    val typing: Boolean get() = typer.busy

    fun start() {
        check(thread == null)
        running = true
        thread = Thread(::run, "electron-emulation").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun stop() {
        running = false
        thread?.join(1000)
        thread = null
        for (drive in slots.indices) saveDisc(drive)
        printer?.close()
        printer = null
    }

    /** Run [command] on the emulation thread before the next frame. */
    fun post(command: (ElectronMachine) -> Unit) { commands += command }

    fun press(key: ElectronKey) = post { it.keyboard.press(key) }
    fun release(key: ElectronKey) = post { it.keyboard.release(key) }
    fun releaseAll() = post {
        it.keyboard.releaseAll()
        natural.reset()
    }

    fun naturalModifier(key: ElectronKey, down: Boolean) = post { natural.modifier(key, down) }
    fun naturalKeyDown(hostKey: Int, stroke: NaturalStroke) = post { natural.keyDown(hostKey, stroke) }
    fun naturalKeyUp(hostKey: Int) = post { natural.keyUp(hostKey) }

    /** BREAK key: CPU reset; RAM survives, so BASIC programs can be OLDed. */
    fun pressBreak() = post { it.reset() }

    /**
     * BREAK with [modifier] held, as the OS reads it while restarting:
     * CONTROL gives a hard reset (memory cleared), SHIFT an autoboot. It
     * waits [delayFrames] first: ADFS only boots on a BREAK after power-on.
     */
    fun pressBreakWith(modifier: ElectronKey, delayFrames: Int = 0) = post {
        typer.enqueueChord(listOf(modifier), holdFrames = MODIFIER_BREAK_FRAMES, delayFrames = delayFrames) { machine -> machine.reset() }
    }

    /** Press keys together briefly, for keys a menu click can't hold down. */
    fun tap(vararg keys: ElectronKey) = post { typer.enqueueChord(keys.toList()) }

    /** Set or clear a breakpoint, as for --break; the debugger window has [debugTarget]. */
    fun setBreakpoint(address: Int, on: Boolean) = debugTarget.setBreakpoint(address, on)

    /** Switch off and on: fresh RAM, ULA power-on state, and cold OS start. The media stay. */
    fun powerCycle() = post { restart(it) }

    /** Switch off, and on again as the machine [createMachine] makes, such as another model. The media stay. */
    fun changeMachine(createMachine: () -> ElectronMachine) = post {
        this.createMachine = createMachine
        restart(it)
    }

    private fun restart(old: ElectronMachine) {
        typer.cancel(old)
        natural.reset()
        preparedFrame = -1
        machine = createMachine().also { fresh ->
            attachMedia(fresh)
            fresh.reset()
        }
        paused = false
    }

    /** Puts the cassette, discs, cartridges and printer into [fresh], as far as it has the hardware for them. */
    private fun attachMedia(fresh: ElectronMachine) {
        fresh.ula.cassette.port = tape
        for (drive in slots.indices) fresh.plus3?.fdc?.drives?.get(drive)?.disc = slots[drive]?.disc
        fresh.plus1?.let { plus1 ->
            cartridges.copyInto(plus1.cartridges)
            plus1.printer = { byte -> print(byte) }
        }
    }

    /**
     * Hands [receive], on the emulation thread, the machine and its media as
     * they are between frames, with [notes] for the host. A disc command under
     * way is finished first. With [embedDiscs] off, a disc saved to a file is
     * saved now and left out, its file named in the notes, for [restore] to read
     * again: the state to resume from does that, so the file stays the disc's
     * only copy. A named state keeps its own copies, so it still works later.
     */
    fun snapshot(notes: Map<String, String>, embedDiscs: Boolean, receive: (ElectronSnapshot) -> Unit) = post {
        receive(takeSnapshot(it, notes, embedDiscs))
    }

    /** [snapshot] of the machine as [stop] left it, taken on the calling thread. */
    fun snapshotAfterStop(notes: Map<String, String>, embedDiscs: Boolean): ElectronSnapshot {
        check(thread == null) { "Stop the emulator first" }
        return takeSnapshot(machine, notes, embedDiscs)
    }

    private fun takeSnapshot(machine: ElectronMachine, notes: Map<String, String>, embedDiscs: Boolean): ElectronSnapshot {
        machine.finishDiscCommand()
        val all = LinkedHashMap(notes)
        val discs = slots.mapIndexed { drive, slot ->
            val file = slot?.file
            if (slot == null || file == null || embedDiscs) return@mapIndexed slot?.disc
            saveDisc(drive)
            if (slot.file == null) return@mapIndexed slot.disc // It couldn't be saved: keep this copy.
            all[discFileNote(drive)] = file.absolutePath
            all[discProtectedNote(drive)] = slot.disc.writeProtected.toString()
            null
        }
        return ElectronSnapshot(machine.model, machine.saveState(), tape, discs, cartridges.toList(), all)
    }

    /**
     * Carries on from [snapshot] on a machine [createMachine] makes, which
     * must be its model, with its tape, discs and cartridges; the ones in now
     * come out. A disc it left in a file is read from there again, write
     * protected as it was; if that fails the drive is left empty and its
     * file is named in the list [done] gets. A disc that came in the snapshot has no
     * file: Save Disc As keeps its changes. [done] gets that list, or the
     * error that kept the machine as it was, on the emulation thread.
     */
    fun restore(
        snapshot: ElectronSnapshot,
        createMachine: () -> ElectronMachine,
        done: (missing: List<String>, error: Exception?) -> Unit = { _, _ -> },
    ) = post { old ->
        val missing = ArrayList<String>()
        val discs = List(2) { drive ->
            snapshot.discs[drive]?.let { return@List Slot(it, null, it.changes) }
            val path = snapshot.notes[discFileNote(drive)] ?: return@List null
            try {
                val file = File(path)
                val disc = DiscFile.load(file)
                if (snapshot.notes[discProtectedNote(drive)] == "true") disc.writeProtected = true
                Slot(disc, file.takeUnless(::isBundled), disc.changes)
            } catch (e: IOException) {
                missing += path
                null
            }
        }
        val fresh = try {
            createMachine().also { fresh ->
                fresh.ula.cassette.port = snapshot.tape
                for (drive in 0..1) fresh.plus3?.fdc?.drives?.get(drive)?.disc = discs[drive]?.disc
                snapshot.restoreInto(fresh)
            }
        } catch (e: Exception) {
            done(emptyList(), e)
            return@post
        }
        for (drive in slots.indices) saveDisc(drive)
        this.createMachine = createMachine
        tape = snapshot.tape
        discs.toTypedArray().copyInto(slots)
        snapshot.cartridges.toTypedArray().copyInto(cartridges)
        fresh.plus1?.printer = { byte -> print(byte) }
        typer.cancel(old)
        natural.reset()
        preparedFrame = -1
        machine = fresh
        paused = false
        done(missing, null)
    }

    /** Put a cassette in the recorder, wound to its start. */
    fun insertTape(cassette: UefTape) = post {
        tape = cassette
        it.ula.cassette.port = cassette
    }

    fun ejectTape() = post {
        tape = null
        it.ula.cassette.port = null
    }

    fun rewindTape() = post { tape?.rewind() }

    /** Hands [receive] the tape in the recorder as a UEF image, or null if there's none; it is called on the emulator thread. */
    fun exportTape(receive: (ByteArray?) -> Unit) = post { receive(tape?.toUef()) }

    /** Put [disc] in the Plus 3's drive 0 or 1; if [file] is given, changes are saved to it. */
    fun insertDisc(drive: Int, disc: Disc, file: File?) = post {
        saveDisc(drive)
        slots[drive] = Slot(disc, file, disc.changes)
        it.plus3?.fdc?.drives?.get(drive)?.disc = disc
    }

    fun ejectDisc(drive: Int) = post {
        saveDisc(drive)
        slots[drive] = null
        it.plus3?.fdc?.drives?.get(drive)?.disc = null
    }

    fun setWriteProtected(drive: Int, on: Boolean) = post { slots[drive]?.disc?.writeProtected = on }

    /**
     * Write the disc in [drive] to [file], and save later changes there too.
     * [done] gets null, or the error, on the emulation thread.
     */
    fun saveDiscAs(drive: Int, file: File, done: (IOException?) -> Unit) = post {
        val slot = slots[drive]
        if (slot == null) {
            done(IOException("There is no disc in drive $drive."))
            return@post
        }
        try {
            DiscFile.save(slot.disc, file)
            slot.file = file
            slot.saved = slot.disc.changes
            done(null)
        } catch (e: IOException) {
            done(e)
        }
    }

    /** Writes a changed disc back to its file. */
    private fun saveDisc(drive: Int) {
        val slot = slots[drive] ?: return
        val file = slot.file ?: return
        if (slot.disc.changes == slot.saved) return
        slot.saved = slot.disc.changes
        try {
            DiscFile.save(slot.disc, file)
        } catch (e: IOException) {
            // Don't keep failing: the disc stays in, and Save Disc As can still save it.
            slot.file = null
            listener.discSaveFailed(drive, file, e)
        }
    }

    /**
     * Plug [cartridge] into the Plus 1's front (0) or rear (1) slot, or empty
     * it with null. Cartridges go in with the power off, so the machine
     * restarts, and the OS finds the ROMs in it.
     */
    fun insertCartridge(slot: Int, cartridge: Cartridge?) = post {
        cartridges[slot] = cartridge
        restart(it)
    }

    /**
     * Send the Plus 1's printer output to the end of [file], or nowhere with
     * null. [done] gets null, or the error opening it, on the emulation thread.
     */
    fun setPrinter(file: File?, done: (IOException?) -> Unit = {}) = post {
        printer?.close()
        printer = null
        printerFile = null
        if (file == null) {
            done(null)
            return@post
        }
        try {
            file.absoluteFile.parentFile?.mkdirs()
            printer = FileOutputStream(file, true)
            printerFile = file
            done(null)
        } catch (e: IOException) {
            done(e)
        }
    }

    private fun print(byte: Int) {
        val out = printer ?: return
        try {
            out.write(byte)
        } catch (e: IOException) {
            printer = null
            runCatching { out.close() }
            printerFile?.let { listener.printerFailed(it, e) }
            printerFile = null
        }
    }

    /**
     * Joystick 1 on the Plus 1: [x] and [y] are -1, 0 or 1 (left or up is -1),
     * held at the end of their travel as a digital stick would.
     */
    fun joystick(x: Int, y: Int, fire: Boolean) = post {
        val stick = it.plus1?.joysticks?.get(0) ?: return@post
        stick.x = travel(-x)
        stick.y = travel(-y)
        stick.fire = fire
    }

    /** -1, 0 or 1 to 0, centre or 255: Acorn's sticks read highest to the left and top. */
    private fun travel(direction: Int): Int = when {
        direction < 0 -> 0
        direction > 0 -> 0xFF
        else -> 0x80
    }

    /** Characters the Electron cannot type are skipped and returned. */
    fun type(text: String, delayFrames: Int = 0): Set<Char> {
        val skipped = text.filter { it != '\t' && CharacterKeys.forCharacter(it, capsLock = true) == null }
        post { typer.enqueue(text, delayFrames) }
        return skipped.toSet()
    }

    fun cancelTyping() = post { typer.cancel(it) }

    fun copyFrame(destination: IntArray) {
        synchronized(frameLock) { published.copyInto(destination) }
    }

    /** Runs what [post] queued. One that fails pauses the machine, as an error in the machine does; the rest still run. */
    private fun runCommands() {
        while (true) {
            val command = commands.poll() ?: return
            try {
                command(machine)
            } catch (e: Exception) {
                paused = true
                listener.stopped(e)
            }
        }
    }

    private fun run() {
        val audio = if (soundEnabled) AudioOutput.open(SAMPLE_RATE, SAMPLE_RATE / 15) else null
        val samples = FloatArray(SAMPLE_RATE / 5)
        var soundMachine: ElectronMachine? = null
        var paceStart = System.nanoTime()
        var paceTicks = 0L

        try {
            while (running) {
                runCommands()
                if (machine !== soundMachine) {
                    machine.ula.sound.startSampling(SAMPLE_RATE, samples.size)
                    soundMachine = machine
                }
                val isPaused = paused
                if (isPaused != reportedPaused) {
                    reportedPaused = isPaused
                    debug.pausedChanged(isPaused)
                    listener.pausedChanged(isPaused)
                }
                debug.tick(machine.cpu, isPaused, frameCount)
                if (isPaused) {
                    audio?.rest()
                    Thread.sleep(10)
                    paceStart = System.nanoTime()
                    paceTicks = 0
                    continue
                }

                val elapsed = try {
                    runFrame()
                } catch (e: Exception) {
                    paused = true
                    listener.stopped(e)
                    continue
                }

                val count = machine.ula.sound.drainSamples(samples)
                if (fastTape && tapeMoving(machine.ula.cassette, tape)) {
                    audio?.rest()
                    paceStart = System.nanoTime()
                    paceTicks = 0
                } else if (audio != null) {
                    audio.write(samples, count, volume)
                } else {
                    paceTicks += elapsed
                    val target = paceStart + paceTicks * NANOS_PER_TICK
                    val ahead = target - System.nanoTime()
                    if (ahead > 0) {
                        Thread.sleep(ahead / 1_000_000, (ahead % 1_000_000).toInt())
                    } else if (ahead < -100_000_000) {
                        // Fell far behind (host stall): don't try to catch up.
                        paceStart = System.nanoTime()
                        paceTicks = 0
                    }
                }
            }
        } finally {
            audio?.close()
        }
    }

    /**
     * Runs until the ULA completes a frame, or until the debugger stops the
     * machine partway through one; returns the elapsed machine ticks.
     */
    private fun runFrame(): Long {
        val machine = machine
        val video = machine.ula.video
        val frame = video.frameNumber
        if (frame != preparedFrame) {
            preparedFrame = frame
            typer.onFrame(machine)
            natural.onFrame(machine.keyboard)
        }
        val start = machine.clock.ticks
        val cpu = machine.cpu
        val debug = debug
        while (video.frameNumber == frame) {
            if (debug.shouldStop(cpu)) {
                paused = true
                // The frame isn't finished: show what the program has drawn so far.
                synchronized(frameLock) { video.drawScreenInto(published) }
                listener.frameReady(frameCount)
                listener.debuggerStopped()
                return machine.clock.ticks - start
            }
            machine.step()
            debug.stepped(cpu)
        }
        synchronized(frameLock) { video.copyFrameInto(published) }
        listener.frameReady(++frameCount)
        val caps = machine.ula.capsLockLed
        if (caps != capsLockLed) {
            capsLockLed = caps
            listener.capsLockChanged(caps)
        }
        val motor = machine.ula.cassette.motorRunning
        if (motor != motorRunning) {
            motorRunning = motor
            listener.motorChanged(motor)
        }
        val discs = machine.plus3?.fdc?.motorOn == true
        if (discs != discMotor) {
            discMotor = discs
            listener.discMotorChanged(discs)
            // The head unloads when the motor stops: a good moment to save what was written.
            if (!discs) for (drive in slots.indices) saveDisc(drive)
        }
        if (machine.cpu.halted) {
            // Like the real machine, a jammed CPU leaves the display running and
            // only BREAK recovers it. Pause so the user knows why it froze.
            paused = true
            val address = (machine.cpu.programCounter - 1) and 0xFFFF
            debug.stopped("Halted by JAM at $%04X".format(address))
            listener.stopped(IllegalStateException(
                "The 6502 executed a JAM opcode at &%04X and halted.".format(address),
            ))
        }
        return machine.clock.ticks - start
    }

    companion object {
        const val SAMPLE_RATE = 48_000

        /** The tape is being read or recorded; past the end of a tape being read, there's nothing to hurry towards. */
        internal fun tapeMoving(cassette: UlaCassette, tape: UefTape?): Boolean =
            tape != null && (cassette.transmitting || cassette.receiving && !tape.atEnd)

        private fun discFileNote(drive: Int) = "disc$drive.file"
        private fun discProtectedNote(drive: Int) = "disc$drive.protected"
        private const val MODIFIER_BREAK_FRAMES = 25
        private const val NANOS_PER_TICK = 1_000_000_000L / ElectronClock.TICKS_PER_SECOND
    }
}
