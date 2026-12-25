// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.dap.DapServer
import elkslop.debugger.DebuggerWindow
import elkslop.electron.Disc
import elkslop.electron.ElectronKey
import elkslop.electron.ElectronLabels
import elkslop.electron.ElectronModel
import elkslop.electron.ElectronSnapshot
import elkslop.electron.UefTape
import elkslop.host.BOOT_FRAMES
import elkslop.host.Cassette
import elkslop.host.DiscFile
import elkslop.host.EditorHost
import elkslop.host.Emulator
import elkslop.host.Options
import elkslop.host.Roms
import elkslop.host.StateFile
import elkslop.host.TapeFile
import elkslop.host.defaultDiscDirectory
import elkslop.host.defaultStateDirectory
import elkslop.host.defaultTapeDirectory
import elkslop.host.isBundled
import elkslop.host.loadCartridge
import elkslop.host.saveDirectory
import java.awt.BorderLayout
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.desktop.QuitStrategy
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.InputEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.imageio.ImageIO
import javax.swing.AbstractAction
import javax.swing.ButtonGroup
import javax.swing.JCheckBoxMenuItem
import javax.swing.JFrame
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JRadioButtonMenuItem
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import kotlin.system.exitProcess

class EmulatorWindow(private val roms: Roms, private val options: Options) : Emulator.Listener {
    /** The model running now. */
    @Volatile private var model = options.model
    private val emulator = Emulator(
        createMachine = machineMaker(model),
        soundEnabled = options.sound,
        listener = this,
    )
    private val frame = JFrame()
    private val screen = ScreenPanel(emulator)
    private val screenshotTaken = AtomicBoolean(false)
    private val isMac = System.getProperty("os.name").startsWith("Mac")
    private lateinit var pauseItem: JCheckBoxMenuItem
    private lateinit var funcLatchItem: JCheckBoxMenuItem
    private lateinit var fastLoadingItem: JCheckBoxMenuItem
    private var naturalLayout = false
    @Volatile private var capsLock = false
    @Volatile private var motorRunning = false
    private var tapeName: String? = null
    private val discNames = arrayOfNulls<String>(2)
    private val cartridgeNames = arrayOfNulls<String>(2)
    private var printerName: String? = null
    @Volatile private var discMotor = false
    private lateinit var joystickItem: JCheckBoxMenuItem
    private val modelItems = HashMap<ElectronModel, JRadioButtonMenuItem>()
    private val writeProtectItems = Array(2) { JCheckBoxMenuItem("Write Protect") }
    private val removeCartridgeItems = Array(2) { slot -> item("Remove Cartridge", null) { insertCartridge(slot, null) } }
    private var stopPrintingItem = item("Stop Printing", null) { setPrinter(null) }

    /** Save the machine on quitting, to carry on from next time; off after Delete Resume State, for screenshots and while an editor debugs. */
    private var saveOnQuit = options.screenshot == null && options.debugPort == null
    /** Where Save State As and Load State last looked. */
    private var stateDirectory: File? = null

    /** Joystick 1 from the arrow keys and Space, when [joystickItem] is on: the keys held now. */
    private val joystickKeys = HashSet<Int>()
    private val debuggerWindow by lazy {
        DebuggerWindow(emulator.debugTarget, "Elkslop Debugger", ElectronLabels::forAddress, AppIcon::install)
    }

    fun show() {
        frame.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        frame.addWindowListener(object : WindowAdapter() {
            override fun windowClosed(e: WindowEvent) {
                emulator.stop()
                saveResumeState()
                exitProcess(0)
            }
        })
        // Quitting from the menu bar or the Dock closes the window, so the discs and the state are saved.
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.APP_QUIT_STRATEGY)) {
            Desktop.getDesktop().setQuitStrategy(QuitStrategy.CLOSE_ALL_WINDOWS)
        }
        AppIcon.install(frame)
        frame.jMenuBar = createMenuBar()
        frame.contentPane.add(screen, BorderLayout.CENTER)
        screen.scale = options.scale
        screen.addKeyListener(keyListener)
        screen.addFocusListener(object : FocusAdapter() {
            // Keys released while another window has focus never reach us.
            override fun focusLost(e: FocusEvent) {
                emulator.releaseAll()
                funcLatchItem.isSelected = false
            }
        })
        updateTitle()
        frame.pack()
        frame.setLocationRelativeTo(null)
        frame.isVisible = true
        screen.requestFocusInWindow()

        for (address in options.breakpoints) emulator.setBreakpoint(address, true)
        options.state?.let { loadState(it) }
        if (options.resumes) resumeFrom(StateFile.resumeFile())
        options.tape?.let { insertTape(it) }
        for ((drive, file) in options.discs.withIndex()) file?.let { insertDisc(drive, it) }
        for ((slot, file) in options.cartridges.withIndex()) insertCartridge(slot, file)
        options.printer?.let { setPrinter(it) }
        // ADFS leaves the drive alone at power-on, so boot with a SHIFT+BREAK once the machine is up.
        if (options.boot) emulator.pressBreakWith(ElectronKey.SHIFT, delayFrames = BOOT_FRAMES)
        options.typeText?.let { emulator.type(it, delayFrames = BOOT_FRAMES) }
        options.run?.let { file ->
            insertTape(file)?.let { cassette ->
                fastLoadingItem.isSelected = true
                emulator.fastTape = true
                emulator.type(cassette.runCommandOn(model) + "\n", delayFrames = BOOT_FRAMES)
                updateTitle()
            }
        }
        emulator.start()
        options.debugPort?.let { startDebugServer(it) }
    }

    /** Waits for an editor, and says where on standard output, which tells the editor that it can connect. */
    private fun startDebugServer(port: Int) {
        val host = EditorHost(
            emulator,
            model = { model },
            inserted = { source ->
                SwingUtilities.invokeLater {
                    tapeName = source.name
                    fastLoadingItem.isSelected = true
                    updateTitle()
                }
            },
            close = { SwingUtilities.invokeLater { frame.dispose() } },
        )
        try {
            val server = DapServer(port, host)
            server.start()
            println("DAP server listening at: 127.0.0.1:${server.port}")
        } catch (e: IOException) {
            System.err.println("Couldn't listen on port $port: ${e.message}")
            JOptionPane.showMessageDialog(frame, "Couldn't listen for an editor on port $port:\n${e.message}", "Elkslop", JOptionPane.ERROR_MESSAGE)
        }
    }

    override fun frameReady(frameCount: Long) {
        screen.repaint()
        val path = options.screenshot ?: return
        if (frameCount >= options.screenshotFrames && !emulator.typing && screenshotTaken.compareAndSet(false, true)) {
            SwingUtilities.invokeLater { saveScreenshotAndExit(path) }
        }
    }

    override fun stopped(error: Throwable) {
        SwingUtilities.invokeLater {
            updateTitle()
            pauseItem.isSelected = true
            JOptionPane.showMessageDialog(
                frame,
                "The emulated machine stopped:\n${error.message ?: error}\n\n" +
                    "Use Machine > Power Cycle to restart, or BREAK (F12) to reset.",
                "Elkslop",
                JOptionPane.ERROR_MESSAGE,
            )
        }
    }

    override fun capsLockChanged(on: Boolean) {
        capsLock = on
        SwingUtilities.invokeLater { updateTitle() }
    }

    override fun motorChanged(on: Boolean) {
        motorRunning = on
        SwingUtilities.invokeLater { updateTitle() }
    }

    override fun pausedChanged(paused: Boolean) {
        SwingUtilities.invokeLater {
            pauseItem.isSelected = paused
            updateTitle()
        }
    }

    override fun debuggerStopped() {
        SwingUtilities.invokeLater { debuggerWindow.show() }
    }

    override fun discMotorChanged(on: Boolean) {
        discMotor = on
        SwingUtilities.invokeLater { updateTitle() }
    }

    override fun discSaveFailed(drive: Int, file: File, error: IOException) {
        SwingUtilities.invokeLater {
            JOptionPane.showMessageDialog(
                frame,
                "Couldn't save the disc in drive $drive to ${file.name}:\n${error.message ?: error}\n\n" +
                    "The disc stays in the drive with its changes. Use Disc > Drive $drive > Save Disc As to keep them.",
                "Elkslop",
                JOptionPane.ERROR_MESSAGE,
            )
        }
    }

    override fun printerFailed(file: File, error: IOException) {
        SwingUtilities.invokeLater {
            printerName = null
            updatePlus1Menu()
            updateTitle()
            JOptionPane.showMessageDialog(frame, "Printing to ${file.name} stopped:\n${error.message ?: error}", "Elkslop", JOptionPane.ERROR_MESSAGE)
        }
    }

    private val keyListener = object : KeyAdapter() {
        override fun keyPressed(e: KeyEvent) {
            // Leave Command shortcuts to the menu bar.
            if (e.isMetaDown) return
            // Handled here, not as a menu accelerator, so Ctrl/Shift+BREAK work:
            // the OS reads those keys from the matrix while it restarts.
            if (e.keyCode == KeyMapping.BREAK_KEY) {
                resume()
                emulator.pressBreak()
                e.consume()
                return
            }
            if (joystickKey(e.keyCode, down = true)) {
                e.consume()
                return
            }
            if (naturalLayout) {
                val modifier = KeyMapping.naturalModifier(e.keyCode)
                if (modifier != null) {
                    emulator.naturalModifier(modifier, down = true)
                } else {
                    val stroke = KeyMapping.naturalStroke(e.keyCode, e.keyChar, e.isControlDown, e.isAltDown || e.isAltGraphDown)
                    if (stroke != null) emulator.naturalKeyDown(e.keyCode, stroke)
                }
                e.consume()
                return
            }
            KeyMapping.forKeyCode(e.keyCode)?.let {
                emulator.press(it)
                e.consume()
            }
        }

        override fun keyReleased(e: KeyEvent) {
            if (joystickKey(e.keyCode, down = false)) {
                e.consume()
                return
            }
            val key = KeyMapping.forKeyCode(e.keyCode)
            if (naturalLayout) {
                val modifier = KeyMapping.naturalModifier(e.keyCode)
                if (modifier != null) emulator.naturalModifier(modifier, down = false) else emulator.naturalKeyUp(e.keyCode)
                e.consume()
            } else if (key != null) {
                emulator.release(key)
                e.consume()
            }
            // A latched FUNC lasts until the next ordinary key is released.
            if (key != null && funcLatchItem.isSelected && key !in MODIFIERS) {
                funcLatchItem.isSelected = false
                setFuncLatch(false)
            }
        }
    }

    /** Moves joystick 1 if [keyCode] is one of its keys and [joystickItem] is on; true if it was. */
    private fun joystickKey(keyCode: Int, down: Boolean): Boolean {
        if (!joystickItem.isSelected || keyCode !in JOYSTICK_KEYS) return false
        if (down) joystickKeys += keyCode else joystickKeys -= keyCode
        fun held(code: Int) = if (code in joystickKeys) 1 else 0
        emulator.joystick(
            x = held(KeyEvent.VK_RIGHT) - held(KeyEvent.VK_LEFT),
            y = held(KeyEvent.VK_DOWN) - held(KeyEvent.VK_UP),
            fire = KeyEvent.VK_SPACE in joystickKeys,
        )
        return true
    }

    private fun setFuncLatch(on: Boolean) {
        when {
            naturalLayout -> emulator.naturalModifier(ElectronKey.FUNC, on)
            on -> emulator.press(ElectronKey.FUNC)
            else -> emulator.release(ElectronKey.FUNC)
        }
    }

    private fun setNaturalLayout(natural: Boolean) {
        naturalLayout = natural
        // Keys held now would never be released by the other layout's handling.
        emulator.releaseAll()
        funcLatchItem.isSelected = false
        updateTitle()
        screen.requestFocusInWindow()
    }

    private fun createMenuBar() = JMenuBar().apply {
        add(JMenu("Machine").apply {
            pauseItem = JCheckBoxMenuItem("Pause").apply {
                accelerator = KeyStroke.getKeyStroke(KeyEvent.VK_F9, 0)
                addActionListener {
                    emulator.paused = isSelected
                    updateTitle()
                }
            }
            add(pauseItem)
            add(item("Power Cycle", null) {
                resume()
                emulator.powerCycle()
            })
            add(JMenu("Restart As").apply {
                val group = ButtonGroup()
                for (m in ElectronModel.entries) {
                    val choice = JRadioButtonMenuItem(m.title + if (m == ElectronModel.DEFAULT) " (default)" else "", m == this@EmulatorWindow.model)
                    choice.addActionListener { restartAs(m) }
                    group.add(choice)
                    modelItems[m] = choice
                    add(choice)
                }
            })
            addSeparator()
            add(item("Save State As...", null) { saveStateAs() })
            add(item("Load State...", null) { chooseState() })
            add(item("Delete Resume State...", null) { deleteResumeState() })
            addSeparator()
            add(JCheckBoxMenuItem("Sound", options.sound).apply {
                isEnabled = options.sound
                addActionListener { emulator.volume = if (isSelected) VOLUME else 0f }
            })
            if (!isMac) {
                addSeparator()
                add(item("Quit", null) { frame.dispose() })
            }
        })
        add(JMenu("Edit").apply {
            add(item("Paste as Typing", shortcut(KeyEvent.VK_V)) { pasteClipboard() })
            add(item("Stop Typing", null) { emulator.cancelTyping() })
        })
        add(createKeysMenu())
        add(JMenu("Tape").apply {
            add(item("Insert Tape...", shortcut(KeyEvent.VK_O)) { chooseTape() })
            add(item("New Blank Tape", null) {
                emulator.insertTape(UefTape.blank())
                tapeName = BLANK_TAPE
                updateTitle()
            })
            add(item("Save Tape As...", shortcut(KeyEvent.VK_S)) { saveTape() })
            addSeparator()
            add(item("Rewind", null) { emulator.rewindTape() })
            add(item("Eject", null) {
                emulator.ejectTape()
                tapeName = null
                updateTitle()
            })
            addSeparator()
            fastLoadingItem = JCheckBoxMenuItem("Fast Loading").apply {
                toolTipText = "Run flat out while the machine reads or records a tape, instead of at 1200 baud"
                addActionListener {
                    emulator.fastTape = isSelected
                    updateTitle()
                }
            }
            add(fastLoadingItem)
        })
        add(JMenu("Disc").apply {
            for (drive in 0..1) add(createDriveMenu(drive))
        })
        add(createPlus1Menu())
        updatePlus1Menu()
        add(JMenu("Debug").apply {
            add(item("Debugger...", shortcut(KeyEvent.VK_D)) { debuggerWindow.show() })
            add(item("Break into Debugger", null) {
                emulator.paused = true
                updateTitle()
                debuggerWindow.show()
            })
        })
        add(JMenu("View").apply {
            val group = ButtonGroup()
            for (scale in 1..3) {
                val choice = JRadioButtonMenuItem("${scale}x", scale == options.scale)
                choice.accelerator = shortcut(KeyEvent.VK_0 + scale)
                choice.addActionListener {
                    screen.scale = scale
                    frame.pack()
                }
                group.add(choice)
                add(choice)
            }
        })
        add(JMenu("Help").apply {
            add(item("Keyboard", null) { showKeyboardHelp() })
        })
    }

    /** One of the Plus 3's two drives. */
    private fun createDriveMenu(drive: Int) = JMenu("Drive $drive").apply {
        add(item("Insert Disc...", if (drive == 0) shortcut(KeyEvent.VK_K) else null) {
            if (needs("Insert Disc", plus3 = true)) chooseDisc(drive)
        })
        add(JMenu("New Blank Disc").apply {
            add(item("ADFS M, Single-Sided (.adf)", null) { if (needs("New Blank Disc", plus3 = true)) insertBlank(drive, 1) })
            add(item("ADFS L, Double-Sided (.adl)", null) { if (needs("New Blank Disc", plus3 = true)) insertBlank(drive, 2) })
        })
        add(item("Save Disc As...", null) { saveDisc(drive) })
        addSeparator()
        add(writeProtectItems[drive].apply {
            toolTipText = "Writes fail with \"Disc protected\", like a disc with its tab open"
            addActionListener { emulator.setWriteProtected(drive, isSelected) }
        })
        add(item("Eject", null) {
            emulator.ejectDisc(drive)
            discNames[drive] = null
            updateTitle()
        })
    }

    private fun createPlus1Menu() = JMenu("Plus 1").apply {
        for ((slot, name) in listOf("Front Slot", "Rear Slot").withIndex()) {
            add(JMenu(name).apply {
                add(item("Insert Cartridge...", null) { if (needs("Insert Cartridge", plus1 = true)) chooseCartridge(slot) })
                add(removeCartridgeItems[slot])
            })
        }
        addSeparator()
        add(item("Print to File...", null) { if (needs("Print to File", plus1 = true)) choosePrinterFile() })
        add(stopPrintingItem)
        addSeparator()
        joystickItem = JCheckBoxMenuItem("Joystick from Keys").apply {
            toolTipText = "The arrow keys move joystick 1 and Space fires, instead of typing"
            addActionListener {
                if (isSelected && !needs("Joystick from Keys", plus1 = true)) isSelected = false
                joystickKeys.clear()
                emulator.joystick(0, 0, false)
                emulator.releaseAll()
                updateTitle()
                screen.requestFocusInWindow()
            }
        }
        add(joystickItem)
    }

    /**
     * True if the machine has the expansion that [action] needs; if not, offers
     * to restart it with that expansion added, and is true if that worked. The
     * Disc and Plus 1 menus stay enabled, as a greyed-out menu doesn't say why.
     */
    private fun needs(action: String, plus1: Boolean = false, plus3: Boolean = false): Boolean {
        if ((!plus1 || model.hasPlus1) && (!plus3 || model.hasPlus3)) return true
        val target = model.adding(plus1, plus3)
        val expansion = if (plus1) "Plus 1" else "Plus 3"
        val answer = JOptionPane.showConfirmDialog(
            frame,
            "$action needs a $expansion. Restart as the ${target.title}?\n" +
                "The tape, discs and cartridges stay in, but the program in memory is lost.",
            action, JOptionPane.OK_CANCEL_OPTION,
        )
        if (answer == JOptionPane.OK_OPTION) restartAs(target)
        screen.requestFocusInWindow()
        return model == target
    }

    private fun updatePlus1Menu() {
        for (slot in 0..1) removeCartridgeItems[slot].isEnabled = cartridgeNames[slot] != null
        stopPrintingItem.isEnabled = printerName != null
    }

    /** Electron keys a host keyboard lacks, or that need a held modifier. */
    private fun createKeysMenu() = JMenu("Keys").apply {
        add(item("BREAK  (F12)", null) {
            resume()
            emulator.pressBreak()
        })
        add(item("CTRL + BREAK  (hard reset)", null) {
            resume()
            emulator.pressBreakWith(ElectronKey.CONTROL)
        })
        add(item("SHIFT + BREAK  (autoboot)", null) {
            resume()
            emulator.pressBreakWith(ElectronKey.SHIFT)
        })
        addSeparator()
        add(item("COPY  (End)", null) { emulator.tap(ElectronKey.COPY) })
        add(item("[  (Shift+End)", null) { emulator.tap(ElectronKey.SHIFT, ElectronKey.COPY) })
        add(item("]  (Ctrl+End)", null) { emulator.tap(ElectronKey.CONTROL, ElectronKey.COPY) })
        // The Electron toggles caps lock with SHIFT + CAPS LK; alone it is FUNC.
        add(item("CAPS LK  (Shift+Tab)", null) { emulator.tap(ElectronKey.SHIFT, ElectronKey.FUNC) })
        add(item("ESCAPE  (Esc)", null) { emulator.tap(ElectronKey.ESCAPE) })
        add(item("DELETE  (Backspace)", null) { emulator.tap(ElectronKey.DELETE) })
        addSeparator()
        add(JMenu("Function Keys").apply {
            for (n in 0..9) {
                add(item("f$n  (FUNC + $n)", null) {
                    emulator.tap(ElectronKey.FUNC, ElectronKey.valueOf("DIGIT_$n"))
                })
            }
        })
        funcLatchItem = JCheckBoxMenuItem("FUNC + Next Key").apply {
            toolTipText = "Hold FUNC until the next key: FUNC + a letter types a BASIC keyword"
            addActionListener {
                setFuncLatch(isSelected)
                screen.requestFocusInWindow()
            }
        }
        add(funcLatchItem)
        addSeparator()
        add(JMenu("Keyboard Layout").apply {
            val group = ButtonGroup()
            add(JRadioButtonMenuItem("Physical (for games)", true).also { choice ->
                choice.toolTipText = "Keys press the Electron key in the same place, so symbols follow the Electron"
                choice.addActionListener { setNaturalLayout(false) }
                group.add(choice)
            })
            add(JRadioButtonMenuItem("Natural (for typing)").also { choice ->
                choice.toolTipText = "Keys type the character your own keyboard layout produces"
                choice.addActionListener { setNaturalLayout(true) }
                group.add(choice)
            })
        })
    }

    private fun item(title: String, key: KeyStroke?, action: () -> Unit) =
        JMenuItem(object : AbstractAction(title) {
            override fun actionPerformed(e: ActionEvent) = action()
        }).apply { accelerator = key }

    /** Command on macOS. Ctrl+Shift elsewhere, so plain Ctrl stays the Electron's. */
    private fun shortcut(keyCode: Int): KeyStroke = KeyStroke.getKeyStroke(
        keyCode,
        if (isMac) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK,
    )

    private fun resume() {
        emulator.paused = false
        pauseItem.isSelected = false
        updateTitle()
    }

    private fun updateTitle() {
        frame.title = "Elkslop - Acorn ${model.title}" +
            (if (capsLock) "  [CAPS]" else "") +
            (if (naturalLayout) "  [NATURAL]" else "") +
            (if (model.hasPlus1 && joystickItem.isSelected) "  [JOYSTICK]" else "") +
            (tapeName?.let { "  [$it]" } ?: "") +
            (if (emulator.fastTape) "  [FAST]" else "") +
            (if (motorRunning) "  [MOTOR]" else "") +
            (if (model.hasPlus3) discNames.withIndex().joinToString("") { (drive, name) -> name?.let { "  [$drive: $it]" } ?: "" } else "") +
            (if (discMotor) "  [DISC]" else "") +
            (if (model.hasPlus1 && printerName != null) "  [PRINTING]" else "") +
            (if (emulator.paused) "  (paused)" else "")
    }

    /** [model] machines, with the ROMs it needs. */
    private fun machineMaker(model: ElectronModel): () -> elkslop.electron.ElectronMachine = { roms.newMachine(model) }

    /** Switches the machine off and on again as [newModel]; the tape, discs and cartridges stay. */
    private fun restartAs(newModel: ElectronModel) {
        if (newModel == model) return
        try {
            roms.check(newModel)
        } catch (e: IOException) {
            modelItems[model]?.isSelected = true
            JOptionPane.showMessageDialog(frame, "Can't start the ${newModel.title}:\n${e.message}", "Restart As", JOptionPane.ERROR_MESSAGE)
            return
        }
        model = newModel
        modelItems[newModel]?.isSelected = true
        resume()
        emulator.changeMachine(machineMaker(newModel))
        updateTitle()
        screen.requestFocusInWindow()
    }

    private fun chooseDisc(drive: Int) {
        val dialog = FileDialog(frame, "Insert Disc in Drive $drive", FileDialog.LOAD)
        dialog.directory = defaultDiscDirectory().path
        dialog.isVisible = true
        val name = dialog.file
        if (name != null) insertDisc(drive, File(dialog.directory, name))
        screen.requestFocusInWindow()
    }

    private fun insertDisc(drive: Int, file: File) {
        try {
            val disc = DiscFile.load(file)
            // A disc inside the app keeps its changes in memory until Save Disc As.
            emulator.insertDisc(drive, disc, file.takeUnless(::isBundled))
            discNames[drive] = file.name
            writeProtectItems[drive].isSelected = disc.writeProtected
            updateTitle()
        } catch (e: IOException) {
            JOptionPane.showMessageDialog(frame, "Couldn't load ${file.name}:\n${e.message ?: e}", "Insert Disc", JOptionPane.ERROR_MESSAGE)
        }
    }

    private fun insertBlank(drive: Int, sides: Int) {
        emulator.insertDisc(drive, Disc.blank(sides), null)
        discNames[drive] = if (sides == 2) "blank .adl" else "blank .adf"
        writeProtectItems[drive].isSelected = false
        updateTitle()
    }

    /** Writes the disc to a file, which then keeps receiving its changes. */
    private fun saveDisc(drive: Int) {
        val dialog = FileDialog(frame, "Save Drive $drive's Disc As", FileDialog.SAVE)
        dialog.directory = saveDirectory(defaultDiscDirectory()).path
        dialog.file = discNames[drive]?.takeIf { !it.startsWith("blank ") && (it.endsWith(".adf") || it.endsWith(".adl")) }
            ?: if (discNames[drive] == "blank .adl") "disc.adl" else "disc.adf"
        dialog.isVisible = true
        val name = dialog.file
        screen.requestFocusInWindow()
        if (name == null) return
        val file = File(dialog.directory, name)
        emulator.saveDiscAs(drive, file) { error ->
            SwingUtilities.invokeLater {
                if (error == null) {
                    discNames[drive] = file.name
                    updateTitle()
                } else {
                    JOptionPane.showMessageDialog(frame, "Couldn't save ${file.name}:\n${error.message ?: error}", "Save Disc As", JOptionPane.ERROR_MESSAGE)
                }
            }
        }
    }

    private fun chooseCartridge(slot: Int) {
        val dialog = FileDialog(frame, "Insert Cartridge in the ${if (slot == 0) "Front" else "Rear"} Slot", FileDialog.LOAD)
        dialog.isVisible = true
        val name = dialog.file
        if (name != null) insertCartridge(slot, File(dialog.directory, name))
        screen.requestFocusInWindow()
    }

    /** Plugs the cartridge in [file] into [slot], or empties it; the machine restarts, as cartridges go in with the power off. */
    private fun insertCartridge(slot: Int, file: File?) {
        val cartridge = try {
            file?.let(::loadCartridge)
        } catch (e: IOException) {
            JOptionPane.showMessageDialog(frame, "Couldn't load ${file?.name}:\n${e.message ?: e}", "Insert Cartridge", JOptionPane.ERROR_MESSAGE)
            return
        }
        resume()
        emulator.insertCartridge(slot, cartridge)
        cartridgeNames[slot] = file?.name
        updatePlus1Menu()
        updateTitle()
    }

    private fun choosePrinterFile() {
        val dialog = FileDialog(frame, "Print to File", FileDialog.SAVE)
        dialog.directory = saveDirectory(File(System.getProperty("user.home"))).path
        dialog.file = "printout.txt"
        dialog.isVisible = true
        val name = dialog.file
        if (name != null) setPrinter(File(dialog.directory, name))
        screen.requestFocusInWindow()
    }

    /** Sends the printer port to the end of [file], or nowhere. */
    private fun setPrinter(file: File?) {
        emulator.setPrinter(file) { error ->
            SwingUtilities.invokeLater {
                printerName = if (error == null) file?.name else null
                updatePlus1Menu()
                updateTitle()
                if (error != null) {
                    JOptionPane.showMessageDialog(frame, "Couldn't print to ${file?.name}:\n${error.message ?: error}", "Print to File", JOptionPane.ERROR_MESSAGE)
                }
            }
        }
    }

    // ---------------------------------------------------------------- save states

    /** The names of the media, so a restored state shows them as they were. */
    private fun stateNotes(): Map<String, String> = buildMap {
        tapeName?.let { put(TAPE_NOTE, it) }
        for (i in 0..1) {
            discNames[i]?.let { put(discNote(i), it) }
            cartridgeNames[i]?.let { put(cartridgeNote(i), it) }
        }
    }

    /** On quitting: saves the machine to carry on from next time. Its discs stay in their files. */
    private fun saveResumeState() {
        if (!saveOnQuit) return
        val file = StateFile.resumeFile()
        try {
            StateFile.save(emulator.snapshotAfterStop(stateNotes(), embedDiscs = false), file)
        } catch (e: Exception) {
            System.err.println("Couldn't save the state to resume from in ${file.path}: ${e.message ?: e}")
        }
    }

    /** At start: carries on from [file], if there is one. A state that can't be read is left, to be replaced on quitting. */
    private fun resumeFrom(file: File) {
        if (!file.isFile) return
        val snapshot = try {
            StateFile.load(file)
        } catch (e: IOException) {
            System.err.println("Starting afresh: couldn't resume from ${file.path}: ${e.message ?: e}")
            return
        }
        if (options.modelChosen && snapshot.model != options.model) return
        restoreSnapshot(snapshot, file.name)
    }

    private fun saveStateAs() {
        val dialog = FileDialog(frame, "Save State As", FileDialog.SAVE)
        dialog.directory = (stateDirectory ?: defaultStateDirectory()).path
        val media = cartridgeNames[0] ?: discNames[0]?.takeIf { !it.startsWith("blank ") } ?: tapeName?.takeIf { it != BLANK_TAPE }
        dialog.file = (media?.substringBeforeLast('.') ?: "elkslop") + ".${StateFile.EXTENSION}"
        dialog.isVisible = true
        val name = dialog.file
        screen.requestFocusInWindow()
        if (name == null) return
        stateDirectory = File(dialog.directory)
        val file = File(dialog.directory, if (name.contains('.')) name else "$name.${StateFile.EXTENSION}")
        // A named state keeps copies of its discs, so it can be loaded however the disc files change.
        emulator.snapshot(stateNotes(), embedDiscs = true) { snapshot ->
            SwingUtilities.invokeLater {
                try {
                    StateFile.save(snapshot, file)
                } catch (e: IOException) {
                    JOptionPane.showMessageDialog(frame, "Couldn't save ${file.name}:\n${e.message ?: e}", "Save State As", JOptionPane.ERROR_MESSAGE)
                }
            }
        }
    }

    private fun chooseState() {
        val dialog = FileDialog(frame, "Load State", FileDialog.LOAD)
        dialog.directory = (stateDirectory ?: defaultStateDirectory()).path
        dialog.isVisible = true
        val name = dialog.file
        screen.requestFocusInWindow()
        if (name == null) return
        stateDirectory = File(dialog.directory)
        loadState(File(dialog.directory, name))
    }

    private fun loadState(file: File) {
        val snapshot = try {
            StateFile.load(file)
        } catch (e: IOException) {
            JOptionPane.showMessageDialog(frame, "Couldn't load ${file.name}:\n${e.message ?: e}", "Load State", JOptionPane.ERROR_MESSAGE)
            return
        }
        restoreSnapshot(snapshot, file.name)
    }

    /** Swaps the running machine and its media for [snapshot]'s, from the file called [name]. */
    private fun restoreSnapshot(snapshot: ElectronSnapshot, name: String) {
        try {
            roms.check(snapshot.model)
        } catch (e: IOException) {
            JOptionPane.showMessageDialog(frame, "Can't carry on from $name on the ${snapshot.model.title}:\n${e.message}", "Load State", JOptionPane.ERROR_MESSAGE)
            return
        }
        emulator.restore(snapshot, machineMaker(snapshot.model)) { missing, error ->
            SwingUtilities.invokeLater {
                if (error != null) {
                    JOptionPane.showMessageDialog(frame, "Couldn't carry on from $name:\n${error.message ?: error}", "Load State", JOptionPane.ERROR_MESSAGE)
                    return@invokeLater
                }
                model = snapshot.model
                modelItems[model]?.isSelected = true
                val notes = snapshot.notes
                tapeName = if (snapshot.tape != null) notes[TAPE_NOTE] ?: "tape" else null
                for (i in 0..1) {
                    val inDrive = snapshot.discs[i] != null || notes.containsKey("disc$i.file") && notes["disc$i.file"] !in missing
                    discNames[i] = if (inDrive) notes[discNote(i)] ?: "disc" else null
                    writeProtectItems[i].isSelected = inDrive &&
                        (snapshot.discs[i]?.writeProtected ?: (notes["disc$i.protected"] == "true"))
                    cartridgeNames[i] = if (snapshot.cartridges[i] != null) notes[cartridgeNote(i)] ?: "cartridge" else null
                }
                updatePlus1Menu()
                resume()
                if (missing.isNotEmpty()) {
                    JOptionPane.showMessageDialog(
                        frame,
                        "These discs couldn't be read, so their drives are empty:\n" + missing.joinToString("\n"),
                        "Load State",
                        JOptionPane.WARNING_MESSAGE,
                    )
                }
            }
        }
    }

    private fun deleteResumeState() {
        val answer = JOptionPane.showConfirmDialog(
            frame,
            "Elkslop saves the machine when you quit, and carries on from there next time.\n" +
                "Delete that saved state? Nothing will be saved when you quit this time,\n" +
                "so Elkslop starts afresh next time. States saved with Save State As stay.",
            "Delete Resume State",
            JOptionPane.OK_CANCEL_OPTION,
        )
        screen.requestFocusInWindow()
        if (answer != JOptionPane.OK_OPTION) return
        saveOnQuit = false
        val file = StateFile.resumeFile()
        if (file.exists() && !file.delete()) {
            JOptionPane.showMessageDialog(frame, "Couldn't delete ${file.path}.", "Delete Resume State", JOptionPane.ERROR_MESSAGE)
        }
    }

    private fun chooseTape() {
        val dialog = FileDialog(frame, "Insert Tape", FileDialog.LOAD)
        dialog.directory = defaultTapeDirectory().path
        dialog.isVisible = true
        val name = dialog.file
        if (name != null) insertTape(File(dialog.directory, name))
        screen.requestFocusInWindow()
    }

    /** Puts [file] in the recorder, building it first if it is a source; null, after saying why, if it can't. */
    private fun insertTape(file: File): Cassette? {
        return try {
            Cassette.open(file).also {
                emulator.insertTape(it.tape)
                tapeName = file.name
                updateTitle()
            }
        } catch (e: IOException) {
            JOptionPane.showMessageDialog(
                frame,
                "Couldn't load ${file.name}:\n${e.message ?: e}",
                "Insert Tape",
                JOptionPane.ERROR_MESSAGE,
            )
            null
        }
    }

    /** Writes the tape in the recorder to a UEF file; recording goes on in memory, so save again after recording more. */
    private fun saveTape() {
        val dialog = FileDialog(frame, "Save Tape As", FileDialog.SAVE)
        dialog.directory = saveDirectory(defaultTapeDirectory()).path
        dialog.file = tapeName?.takeIf { it.endsWith(".uef") } ?: "tape.uef"
        dialog.isVisible = true
        val name = dialog.file
        screen.requestFocusInWindow()
        if (name == null) return
        val file = File(dialog.directory, if (name.contains('.')) name else "$name.uef")
        emulator.exportTape { image ->
            // Write the file off the emulator thread, so it doesn't stall a frame.
            SwingUtilities.invokeLater {
                if (image == null) {
                    JOptionPane.showMessageDialog(frame, "There is no tape in the recorder.", "Save Tape As", JOptionPane.WARNING_MESSAGE)
                    return@invokeLater
                }
                try {
                    TapeFile.save(image, file)
                    tapeName = file.name
                    updateTitle()
                } catch (e: IOException) {
                    JOptionPane.showMessageDialog(frame, "Couldn't save ${file.name}:\n${e.message ?: e}", "Save Tape As", JOptionPane.ERROR_MESSAGE)
                }
            }
        }
    }

    private fun pasteClipboard() {
        val text = try {
            Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as String
        } catch (e: Exception) {
            return
        }
        val skipped = emulator.type(text)
        if (skipped.isNotEmpty()) {
            JOptionPane.showMessageDialog(
                frame,
                "The Electron keyboard can't type these characters, so they were skipped:\n" +
                    skipped.joinToString(" ") { if (it.isWhitespace()) "U+%04X".format(it.code) else it.toString() },
                "Paste as Typing",
                JOptionPane.WARNING_MESSAGE,
            )
        }
    }

    private fun showKeyboardHelp() {
        JOptionPane.showMessageDialog(
            frame,
            """
            Keys > Keyboard Layout chooses how keys map. [NATURAL] in the title bar shows it.
            Natural types the character your own keyboard produces. Letters still follow
            CAPS LK, and the key you pressed last replaces any key still held down.
            Physical, the default, is for games and keeps the Electron's symbols:
              Shift+2 = "    Shift+' = *    Shift+; = +    Shift+- = =    Shift+0 = @

            Electron key        Host key
            CAPS LK / FUNC      Tab or Alt/Option  (Shift+Tab toggles caps lock)
            COPY                End   (Shift+End = [   Ctrl+End = ])
            DELETE              Backspace or Delete
            ESCAPE              Esc
            BREAK               F12   (Ctrl+F12 = hard reset; Shift+F12 = autoboot)
            Cursor keys         Arrows
            ^ ~ / | \ / £ { / _ }    = / \ / [ / ]   (Physical; the Electron's cursor keys)

            The Keys menu taps COPY, [ and ], CAPS LK, ESCAPE, BREAK variants and f0-f9.
            FUNC + Next Key holds FUNC for the next key you press.
            The title bar shows [CAPS] while CAPS LK is on.

            Pause: F9.   Paste as Typing types text from the clipboard.
            Tapes: insert one from the Tape menu, then type CHAIN "" and RETURN.
            Tape > Fast Loading skips the wait; [FAST] in the title bar shows it's on.
            To save: Tape > New Blank Tape, SAVE "NAME", RETURN, then Tape > Save Tape As
            once the motor stops (the tape is only written to a file then).

            Machine > Restart As adds a Plus 1 (cartridges, joystick, printer), a Plus 3
            (a disc drive with ADFS), or both. With a Plus 3, *TAPE switches to tapes
            and *ADFS back; *MOUNT reads a disc, and SHIFT+BREAK boots it.
            Plus 1 > Joystick from Keys: the arrows move joystick 1 and Space fires.
            """.trimIndent(),
            "Keyboard",
            JOptionPane.PLAIN_MESSAGE,
        )
    }

    private fun saveScreenshotAndExit(path: File) {
        path.absoluteFile.parentFile?.mkdirs()
        ImageIO.write(screen.snapshot(), "png", path)
        println("Saved ${path.absolutePath}")
        frame.dispose()
    }

    private companion object {
        const val VOLUME = 0.25f
        const val BLANK_TAPE = "blank tape"
        const val TAPE_NOTE = "tape.name"
        fun discNote(drive: Int) = "disc$drive.name"
        fun cartridgeNote(slot: Int) = "cartridge$slot.name"
        val MODIFIERS = setOf(ElectronKey.SHIFT, ElectronKey.CONTROL, ElectronKey.FUNC)
        val JOYSTICK_KEYS = setOf(KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_SPACE)
    }
}
