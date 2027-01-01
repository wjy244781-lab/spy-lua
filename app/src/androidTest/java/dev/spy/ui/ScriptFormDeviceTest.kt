package dev.spy.ui

import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.spy.Spy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Exercise the real Android controls, the Lua prelude, and the binary wire together. */
@RunWith(AndroidJUnit4::class)
class ScriptFormDeviceTest {
    private fun View.widgets(): List<View> = buildList {
        add(this@widgets)
        val group = this@widgets as? ViewGroup
        if (group != null) repeat(group.childCount) { addAll(group.getChildAt(it).widgets()) }
    }

    private fun respond(title: String, action: (List<View>) -> Unit) {
        val deadline = SystemClock.elapsedRealtime() + 6_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var handled: Result<Unit>? = null
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                for (window in WindowInspector.getGlobalWindowViews()) {
                    if (!window.isShown || window.findViewById<View>(android.R.id.button1) == null) continue
                    val views = window.widgets()
                    if (views.filterIsInstance<TextView>().any { it.text.toString() == title }) {
                        handled = runCatching { action(views) }
                        break
                    }
                }
            }
            handled?.let { return it.getOrThrow() }
            SystemClock.sleep(50)
        }
        fail("没有显示 $title " + Spy.logs().takeLast(3))
    }

    private fun List<View>.click(id: Int = android.R.id.button1) {
        assertTrue(first { it.id == id }.performClick())
    }

    @Test fun validateSaveForgetAndCancel() {
        val name = "form-" + UUID.randomUUID() + ".lua"
        val key = "${name.length}:$name:daily"
        val prefs = Spy.context.getSharedPreferences("form_presets", Context.MODE_PRIVATE)
        require(Spy.state == "idle")
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                Spy.run(name, """
                    local fields = {
                        {name='步数', type='number', integer=true, min=1, max=5},
                        {name='模式', type='select', options={'快','慢'}},
                        {name='项目', type='multi', options={'甲','乙'}, default={'乙'}},
                        {name='进度', type='switch', default=true}
                    }
                    local function form(title)
                        return showConfig(fields, {title=title, remember=true, preset='daily'})
                    end
                    local result = form('第一次输入')
                    assert(result['步数'] == 3 and math.type(result['步数']) == 'integer')
                    assert(result['模式'] == '慢' and result['进度'])
                    assert(table.concat(result['项目']) == '甲乙')
                    assert(form('回填检查') == nil)
                    assert(dialog.input('输入值', '预填') == '预填')
                    assert(not dialog.confirm('取消确认'))
                    assert(dialog.alert('完成提示'))
                    log('form-ok-$name')
                """.trimIndent())
                respond("第一次输入") { views ->
                    val count = views.filterIsInstance<EditText>().single()
                    count.setText("8")
                    views.click()
                    assertNotNull(count.error)
                    assertFalse(prefs.contains(key))
                    count.setText("3")
                    views.filterIsInstance<Spinner>().single().setSelection(1)
                    val boxes = views.filterIsInstance<CheckBox>()
                    boxes.single { it.text == "甲" }.isChecked = true
                    val save = boxes.single { it.text == "保存本次配置" }
                    assertFalse(save.isChecked)
                    save.isChecked = true
                    views.click()
                }
                respond("回填检查") { views ->
                    assertTrue(prefs.contains(key))
                    assertEquals("3", views.filterIsInstance<EditText>().single().text.toString())
                    assertFalse(views.filterIsInstance<CheckBox>().single { it.text == "保存本次配置" }.isChecked)
                    views.click(android.R.id.button3)
                }
                respond("输入值") { views ->
                    assertFalse(prefs.contains(key))
                    views.click()
                }
                respond("取消确认") { it.click(android.R.id.button2) }
                respond("完成提示") { it.click() }
                val deadline = SystemClock.elapsedRealtime() + 5_000
                while (Spy.state != "idle" && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25)
                assertTrue(Spy.logs().any { it.contains("form-ok-$name") })
            } finally {
                if (Spy.state != "idle") Spy.stop()
                prefs.edit().remove(key).apply()
            }
        }
    }
}
