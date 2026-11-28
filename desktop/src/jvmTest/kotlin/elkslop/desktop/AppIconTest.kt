// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

class AppIconTest {
    @Test
    fun rendersCrispAcornAtAnySize() {
        val icon = AppIcon.render(512)
        assertEquals(512, icon.width)
        assertEquals(0, icon.getRGB(0, 0) ushr 24, "corners are transparent")
        // The acorn is 224 x 384 here, from (144, 64): about 10.7 pixels to a grid cell.
        assertEquals(AppIcon.BROWN, icon.getRGB(256, 30), "brown above the acorn")
        assertEquals(AppIcon.GREEN, icon.getRGB(256, 176), "green cup, grid cell (10, 10)")
        assertEquals(AppIcon.BROWN, icon.getRGB(256, 64 + 22 * 32 / 3 + 5), "brown line under the cup, grid row 22")
        assertEquals(AppIcon.GREEN, icon.getRGB(256, 64 + 25 * 32 / 3 + 5), "green nut, grid row 25")
        File("build/icon").mkdirs()
        ImageIO.write(icon, "png", File("build/icon/elkslop-512.png"))
    }
}
