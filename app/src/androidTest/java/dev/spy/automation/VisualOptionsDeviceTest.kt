package dev.spy.automation

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualOptionsDeviceTest {
    @Test fun rendersThresholdAndInvertOnAndroidAndSupportsEmptyLuaTable() {
        val options = VisualOptions(JSONArray("""[{"mode":"binary","threshold":3,"invert":true}]"""), 0, "filter")
        val bitmap = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888)
        try {
            bitmap.setPixel(0, 0, 0xff030303.toInt())
            bitmap.setPixel(1, 0, 0xff040404.toInt())
            options.filter.render(bitmap) {}
            assertEquals(-1, bitmap.getPixel(0, 0))
            assertEquals(0xff000000.toInt(), bitmap.getPixel(1, 0))
        } finally {
            bitmap.recycle()
        }
        assertEquals(listOf(1.0), VisualOptions(JSONArray("[[]]"), 0).scales)
    }

    @Test fun rejectsBadScalesUnknownKeysAndMisplacedParameters() {
        val opts = VisualOptions(JSONArray("""[{"scales":[2,0.5],"direction":"br"}]"""), 0, "scales", "direction")
        assertEquals(ScanOrder.BOTTOM_RIGHT, opts.order)
        assertEquals(listOf(2.0, 0.5), opts.scales)
        for (json in listOf("""[{"scales":[]}]""", """[{"scales":[4.1]}]""",
            """[{"region":[0,0,100]}]""", """[{"overwrite":true}]""",
            """[{"direction":"top"}]""", """[{"mode":"rgb"},3]""")) {
            assertThrows(IllegalArgumentException::class.java) {
                VisualOptions(JSONArray(json), 0, "scales", "direction", "filter")
            }
        }
    }
}
