// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.electron.Disc
import elkslop.electron.ElectronMachine
import elkslop.electron.ElectronModel
import elkslop.electron.ElectronSnapshot
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Discs that live in files, through the [Emulator] running in real time: what
 * the machine writes must reach the file, and the state to resume from leaves
 * the disc in its file and reads it back from there. Adapted from Beebslop's.
 */
class EmulatorDiscTest {
    private val roms = Roms.load(null, ElectronModel.PLUS_3)
    private val directory = Files.createTempDirectory("elkslop").toFile()
    private val file = File(directory, "work.adf").also { DiscFile.save(Disc.blank(1), it) }
    private val running = ArrayList<Emulator>()

    private fun newMachine() = roms.newMachine(ElectronModel.PLUS_3)

    private fun emulator(): Emulator = Emulator(
        createMachine = ::newMachine,
        soundEnabled = false,
        listener = object : Emulator.Listener {
            override fun frameReady(frameCount: Long) {}
            override fun stopped(error: Throwable) = error.printStackTrace()
            override fun discSaveFailed(drive: Int, file: File, error: IOException) = error.printStackTrace()
        },
    ).also { running += it }

    @AfterTest
    fun cleanUp() {
        for (emulator in running) emulator.stop()
        directory.deleteRecursively()
    }

    /** Runs [block] on the emulation thread and waits for its result. */
    private fun <T> Emulator.onThread(block: (ElectronMachine) -> T): T {
        val result = CompletableFuture<T>()
        post { result.complete(block(it)) }
        return result.get(10, TimeUnit.SECONDS)
    }

    private fun Emulator.waitFor(what: String, seconds: Int = 20, done: (List<String>) -> Boolean) {
        val until = System.nanoTime() + seconds * 1_000_000_000L
        while (true) {
            val screen = onThread { it.screenText() }
            if (done(screen)) return
            check(System.nanoTime() < until) { "Timed out waiting for $what:\n" + screen.joinToString("\n") }
            Thread.sleep(50)
        }
    }

    /** Types [command] and waits until BASIC's prompt is back after it. */
    private fun Emulator.command(command: String, delayFrames: Int = 0) {
        type("$command\n", delayFrames = delayFrames)
        waitFor(command) { screen ->
            screen.any { it.startsWith(">$command") } && screen.last { it.isNotEmpty() }.removeSuffix("_") == ">"
        }
    }

    /** Starts a machine with the disc in [file] in drive 0, and saves a program on it. */
    private fun saveProgram(): Emulator = emulator().apply {
        insertDisc(0, DiscFile.load(file), file)
        start()
        command("*MOUNT", delayFrames = BOOT_FRAMES)
        command("10 PRINT 6*7")
        command("SAVE \"PROG\"")
    }

    /** Whether the first name in the root directory is PROG. ADFS keeps attributes in the top bits of a name. */
    private fun fileHoldsTheProgram(): Boolean {
        val entry = 2 * Disc.SECTOR_SIZE + 5
        val name = DiscFile.load(file).toImage().copyOfRange(entry, entry + 4)
        return name.map { (it.toInt() and 0x7F).toChar() }.joinToString("") == "PROG"
    }

    @Test
    fun aChangedDiscIsSavedToItsFileWhenTheDriveStops() {
        assertFalse(fileHoldsTheProgram())
        saveProgram().waitFor("the file to be saved") { fileHoldsTheProgram() }
    }

    @Test
    fun theResumeStateReadsItsDiscFromTheFile() {
        val first = saveProgram()
        first.stop()
        val snapshot = ElectronSnapshot.parse(first.snapshotAfterStop(emptyMap(), embedDiscs = false).toBytes())
        assertNull(snapshot.discs[0], "the disc stays in its file")
        assertEquals(file.absolutePath, snapshot.notes["disc0.file"])
        assertTrue(fileHoldsTheProgram(), "the disc was saved to its file")

        val (second, missing) = resume(snapshot)
        assertEquals(emptyList(), missing)
        second.command("NEW")
        second.command("LOAD \"PROG\"")
        second.type("RUN\n")
        second.waitFor("the program to run") { screen -> screen.any { it.trim() == "42" } }
        second.stop()

        // A disc file that has gone leaves its drive empty, and says so.
        assertTrue(file.delete())
        val (third, nowMissing) = resume(snapshot)
        assertEquals(listOf(file.absolutePath), nowMissing)
        assertNull(third.onThread { it.plus3!!.fdc.drives[0].disc })
    }

    /** A new emulator carrying on from [snapshot], and the disc files it couldn't read. */
    private fun resume(snapshot: ElectronSnapshot): Pair<Emulator, List<String>> {
        val emulator = emulator()
        val result = CompletableFuture<List<String>>()
        emulator.restore(snapshot, ::newMachine) { missing, error ->
            if (error == null) result.complete(missing) else result.completeExceptionally(error)
        }
        emulator.start()
        return emulator to result.get(10, TimeUnit.SECONDS)
    }
}
