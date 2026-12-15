// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.electron.Disc
import elkslop.electron.ElectronModel
import elkslop.electron.ElectronSnapshot
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StateFileTest {
    @Test
    fun savesAndLoadsAState() {
        val directory = Files.createTempDirectory("elkslop").toFile()
        try {
            val file = File(directory, "game.${StateFile.EXTENSION}")
            val disc = Disc.blank(sides = 2)
            val snapshot = ElectronSnapshot(
                ElectronModel.PLUS_3, byteArrayOf(1, 2, 3), discs = listOf(null, disc), notes = mapOf("disc1.name" to "work.adl"),
            )
            StateFile.save(snapshot, file)
            assertEquals(listOf(file.name), directory.list()!!.toList(), "no temporary file is left")
            val loaded = StateFile.load(file)
            assertEquals(ElectronModel.PLUS_3, loaded.model)
            assertContentEquals(byteArrayOf(1, 2, 3), loaded.machine)
            assertContentEquals(disc.toImage(), loaded.discs[1]!!.toImage())
            assertEquals("work.adl", loaded.notes["disc1.name"])

            val tape = File(directory, "tape.uef").apply { writeBytes(File("../tapes/intro-english.uef").readBytes()) }
            assertFailsWith<IOException> { StateFile.load(tape) }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun theResumeStateIsKeptWithTheUsersSettings() {
        val file = StateFile.resumeFile()
        assertEquals("resume.${StateFile.EXTENSION}", file.name)
        assertTrue(file.path.startsWith(System.getProperty("user.home")) || System.getenv("XDG_STATE_HOME") != null || System.getenv("APPDATA") != null)
    }

    @Test
    fun optionsThatSetUpTheMachineStartAfresh() {
        assertTrue(Options.parse(arrayOf()).resumes)
        assertTrue(Options.parse(arrayOf("--model", "plus3", "--scale", "2")).resumes)
        assertFalse(Options.parse(arrayOf("--tape", "x.uef")).resumes)
        assertFalse(Options.parse(arrayOf("--type", "RUN")).resumes)
        assertFalse(Options.parse(arrayOf("--screenshot", "x.png")).resumes)
        val state = Options.parse(arrayOf("--state", "game.elkstate"))
        assertFalse(state.resumes)
        assertEquals(File("game.elkstate"), state.state)
        assertFailsWith<IllegalArgumentException> { Options.parse(arrayOf("--state", "game.elkstate", "--model", "plus1")) }
        assertFailsWith<IllegalArgumentException> { Options.parse(arrayOf("--state", "game.elkstate", "--tape", "x.uef")) }
    }
}
