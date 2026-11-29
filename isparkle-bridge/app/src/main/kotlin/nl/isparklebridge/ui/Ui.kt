package nl.isparklebridge.ui

import android.app.Activity
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView

/** Kleine hulpfuncties om eenvoudige schermen in code op te bouwen (geen extra bibliotheken). */
fun Activity.dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

fun Activity.page(build: LinearLayout.() -> Unit): ScrollView {
    val column = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(16), dp(20), dp(32))
        build()
    }
    return ScrollView(this).apply {
        fitsSystemWindows = true
        addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}

fun LinearLayout.heading(text: String): TextView = TextView(context).also {
    it.text = text
    it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
    it.setTypeface(it.typeface, Typeface.BOLD)
    it.setPadding(0, (18 * resources.displayMetrics.density).toInt(), 0, (6 * resources.displayMetrics.density).toInt())
    addView(it)
}

fun LinearLayout.label(text: String = "", sizeSp: Float = 15f, mono: Boolean = false): TextView = TextView(context).also {
    it.text = text
    it.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    if (mono) it.typeface = Typeface.MONOSPACE
    it.setTextIsSelectable(mono)
    it.setPadding(0, 4, 0, 4)
    addView(it)
}

fun LinearLayout.button(text: String, onClick: () -> Unit): Button = Button(context).also {
    it.text = text
    it.isAllCaps = false
    it.setOnClickListener { onClick() }
    addView(it)
}

fun LinearLayout.row(build: LinearLayout.() -> Unit): LinearLayout = LinearLayout(context).also {
    it.orientation = LinearLayout.HORIZONTAL
    it.build()
    for (i in 0 until it.childCount) {
        it.getChildAt(i).layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    addView(it)
}

fun LinearLayout.field(label: String, value: String, numeric: Boolean = false, password: Boolean = false, hint: String = ""): EditText {
    label(label, 13f)
    return EditText(context).also {
        it.setText(value)
        it.hint = hint
        it.isSingleLine = true
        it.inputType = when {
            password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            numeric -> InputType.TYPE_CLASS_NUMBER
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        addView(it)
    }
}

fun LinearLayout.switch(text: String, checked: Boolean): Switch = Switch(context).also {
    it.text = text
    it.isChecked = checked
    it.setPadding(0, 12, 0, 12)
    addView(it)
}

fun <T> LinearLayout.spinner(items: List<T>, selected: T, name: (T) -> String, onSelect: ((T) -> Unit)? = null): Spinner =
    Spinner(context).also { sp ->
        sp.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, items.map(name))
        sp.setSelection(items.indexOf(selected).coerceAtLeast(0))
        if (onSelect != null) {
            sp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                var first = true
                override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (first) { first = false; return }
                    onSelect(items[pos])
                }
                override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
            }
        }
        addView(sp)
    }

fun LinearLayout.divider() = View(context).also {
    it.setBackgroundColor(0x33888888)
    addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 2).apply { topMargin = 16; bottomMargin = 8 })
}
