package dev.screenlens

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** A made-up Chinese food-ordering screen, or a chat, for learning the bubble and for testing. */
class PracticeActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun label(t: String, size: Float, color: Int = Color.rgb(30, 30, 30)) = TextView(this).apply { text = t; textSize = size; setTextColor(color); setPadding(dp(14), dp(7), dp(14), dp(7)) }
        fun row(vararg t: String) = LinearLayout(this).apply {
            t.forEach { addView(label(it, 15f).apply { gravity = Gravity.CENTER; isClickable = true }, LinearLayout.LayoutParams(0, -2, 1f)) }
        }
        chatting = intent.getBooleanExtra("chat", false)
        if (chatting) { setContentView(chat(::dp, ::label)); return }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("练习餐厅（人民广场店）", 21f))
            addView(label("营业中  配送费¥3  约35分钟", 14f, Color.GRAY))
            addView(row("外卖", "堂食", "自取", "优惠券"))
            addView(label("满100减20", 14f, Color.rgb(200, 40, 40)))
            for ((n, p) in listOf("宫保鸡丁" to "¥38 月售1,204", "麻婆豆腐（微辣）" to "¥26 月售862", "西红柿炒鸡蛋" to "¥22 8折", "扬州炒饭" to "¥18 已售罄", "珍珠奶茶 少冰半糖" to "¥15 月售3,310")) {
                addView(label(n, 18f)); addView(label(p, 14f, Color.GRAY))
                addView(Button(this@PracticeActivity).apply { text = "选规格"; setBackgroundColor(Color.rgb(255, 232, 160)); setTextColor(Color.BLACK); setOnClickListener { Toast.makeText(context, "已选", Toast.LENGTH_SHORT).show() } }, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.END })
            }
            addView(label("请在下单前确认您的收货地址和联系电话 13812345678", 14f))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.WHITE)
            addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(label("合计 ¥64", 18f), LinearLayout.LayoutParams(0, -2, 1f))
                addView(Button(context).apply { text = "去结算"; setBackgroundColor(Color.rgb(255, 196, 0)); setTextColor(Color.BLACK) }, LinearLayout.LayoutParams(dp(130), dp(54)))
            })
        })
    }

    override fun onDestroy() { if (isFinishing) chatting = false; super.onDestroy() }

    private fun chat(dp: (Int) -> Int, label: (String, Float, Int) -> TextView) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        fitsSystemWindows = true
        setBackgroundColor(Color.rgb(237, 237, 237))
        addView(label("小林", 19f, Color.BLACK))
        fun said(mine: Boolean, t: String) = addView(label(t, 17f, Color.BLACK).apply {
            background = Ui(context).box(if (mine) Color.rgb(149, 236, 105) else Color.WHITE, 10); maxWidth = dp(280)
        }, LinearLayout.LayoutParams(-2, -2).apply { gravity = if (mine) Gravity.END else Gravity.START; setMargins(dp(14), dp(8), dp(14), dp(8)) })
        said(false, "你好！到上海了吗？"); said(true, "到了，谢谢！")
        said(false, "太好了！明天晚上有空吗？我想请你吃火锅，就在人民广场附近，大概七点左右。"); said(false, "你能吃辣吗？")
        addView(View(context), LinearLayout.LayoutParams(-1, 0, 1f))
        addView(EditText(context).apply { hint = "Message"; setTextColor(Color.BLACK); setHintTextColor(Color.GRAY); setBackgroundColor(Color.WHITE); setPadding(dp(14), dp(12), dp(14), dp(12)) }, LinearLayout.LayoutParams(-1, -2))
    }

    companion object { var chatting = false }
}
