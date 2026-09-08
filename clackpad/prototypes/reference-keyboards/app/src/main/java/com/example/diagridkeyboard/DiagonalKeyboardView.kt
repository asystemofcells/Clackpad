package com.example.diagridkeyboard

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import kotlin.math.max
import kotlin.math.min

class DiagonalKeyboardView(context: Context) : View(context) {
    enum class Action { CHAR, BACKSPACE, SPACE, ENTER, LEFT }
    data class Key(val label:String, val action:Action=Action.CHAR)
    var target: EditText? = null
    private var downKey: Key? = null
    private val paths=mutableListOf<Pair<Path,Key>>()
    private val rows=listOf(
        listOf("Q","W","E","R","T","Y","U","I","O","P"),
        listOf("•","−","\$","+","−","#","/","2","3","0"),
        listOf("A","S","D","F","G","H","J","K","L","DEL"),
        listOf(":", ";","'","*","/","=","4","5","6","←"),
        listOf("Z","X","C","V","SPACE","⌘","B","N","M","↵"),
        listOf("(",")",",","?","·","0","7","8","9","◀")
    )
    private val fill=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.FILL}
    private val stroke=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;color=Color.rgb(174,178,173);strokeWidth=1.5f}
    private val label=Paint(Paint.ANTI_ALIAS_FLAG).apply{textAlign=Paint.Align.CENTER;typeface=Typeface.create(Typeface.MONOSPACE,Typeface.NORMAL)}

    init{setBackgroundColor(Color.rgb(238,239,237));isFocusable=true}

    override fun onDraw(c:Canvas){
        super.onDraw(c);paths.clear()
        val diagonal=min(width/10.5f,height/3.5f)
        val ox=(width-diagonal*10.5f)/2f
        val oy=(height-diagonal*3.5f)/2f
        rows.forEachIndexed{r,row->
            row.forEachIndexed{i,raw->
                val key=when(raw){"DEL"->Key("DEL",Action.BACKSPACE);"SPACE"->Key("SPACE",Action.SPACE);"↵"->Key("↵",Action.ENTER);"←","◀"->Key(raw,Action.LEFT);else->Key(raw)}
                val cx=ox+(i+.5f+if(r%2==1).5f else 0f)*diagonal
                val cy=oy+(r*.5f+.5f)*diagonal
                val half=diagonal/2f
                val p=Path().apply{moveTo(cx,cy-half);lineTo(cx+half,cy);lineTo(cx,cy+half);lineTo(cx-half,cy);close()}
                fill.color=if(key==downKey)Color.rgb(218,222,218)else Color.rgb(241,242,240)
                c.drawPath(p,fill);c.drawPath(p,stroke);paths+=p to key
                label.color=if(r%2==1)Color.rgb(229,54,85)else Color.rgb(101,106,102)
                label.typeface=Typeface.create(Typeface.MONOSPACE,if(r%2==1)Typeface.BOLD else Typeface.NORMAL)
                label.textSize=when{raw.length>3->diagonal*.13f;raw.length>1->diagonal*.17f;else->diagonal*.24f}
                c.drawText(raw,cx,cy-((label.descent()+label.ascent())/2),label)
            }
        }
    }
    override fun onTouchEvent(e:MotionEvent):Boolean{
        val key=paths.lastOrNull{it.first.contains(e.x,e.y)}?.second
        when(e.action){MotionEvent.ACTION_DOWN->{downKey=key;invalidate()};MotionEvent.ACTION_UP->{if(key!=null&&key==downKey)press(key);downKey=null;invalidate();performClick()};MotionEvent.ACTION_CANCEL->{downKey=null;invalidate()}}
        return true
    }
    override fun performClick():Boolean{super.performClick();return true}
    private fun press(k:Key){val e=target?:return;val s=max(0,e.selectionStart);when(k.action){Action.BACKSPACE->if(s>0){e.text.delete(s-1,s);e.setSelection(s-1)};Action.SPACE->{e.text.insert(s," ");e.setSelection(s+1)};Action.ENTER->{e.text.insert(s,"\n");e.setSelection(s+1)};Action.LEFT->e.setSelection(max(0,s-1));Action.CHAR->{e.text.insert(s,k.label.lowercase());e.setSelection(s+k.label.length)}}}
}
