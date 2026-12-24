package dev.screenlens

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** A made-up Chinese food-ordering screen, for learning the bubble and for testing. */
class PracticeActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun label(t: String, size: Float, color: Int = Color.rgb(30, 30, 30)) = TextView(this).apply { text = t; textSize = size; setTextColor(color); setPadding(dp(14), dp(7), dp(14), dp(7)) }
        fun row(vararg t: String) = LinearLayout(this).apply {
            t.forEach { addView(label(it, 15f).apply { gravity = Gravity.CENTER; isClickable = true }, LinearLayout.LayoutParams(0, -2, 1f)) }
        }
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
}
