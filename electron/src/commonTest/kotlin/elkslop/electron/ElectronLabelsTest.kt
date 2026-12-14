// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ElectronLabelsTest {
    @Test
    fun namesTheOsAndTheUla() {
        assertEquals("OSWRCH", ElectronLabels.forAddress(0xFFEE))
        assertEquals("IND3V", ElectronLabels.forAddress(0x0234))
        assertEquals("ULA_PAGING", ElectronLabels.forAddress(0xFE05))
        assertEquals("ULA_PALETTE_F", ElectronLabels.forAddress(0xFE0F))
    }

    @Test
    fun namesTheExpansionsWhereTheyDecode() {
        assertEquals("PLUS1_ADC", ElectronLabels.forAddress(Plus1.ADC))
        assertEquals("PLUS1_PRINTER", ElectronLabels.forAddress(Plus1.PRINTER))
        assertEquals("PLUS1_STATUS", ElectronLabels.forAddress(Plus1.STATUS))
        assertEquals("PLUS3_DRIVE_CONTROL", ElectronLabels.forAddress(Plus3.CONTROL))
        assertEquals(
            listOf("FDC_COMMAND_STATUS", "FDC_TRACK", "FDC_SECTOR", "FDC_DATA"),
            (0..3).map { ElectronLabels.forAddress(Plus3.FDC + it) },
        )
        assertNull(ElectronLabels.forAddress(0xFCC1))
    }
}
