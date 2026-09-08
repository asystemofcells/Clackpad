package com.example.diagridkeyboard

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import kotlin.math.max

class PhysicalKeyboardView(context: Context, private val theme: Theme) : View(context) {
    enum class Theme { BLACK_DECK, WHITE_SLAB }
    data class Key(val label: String, val alt: String = "", val weight: Float = 1f)
    var target: EditText? = null
    private val rows = listOf(
        listOf("Q" to "1","W" to "2","E" to "3","R" to "4","T" to "5","Y" to "6","U" to "7","I" to "8","O" to "9","P" to "0").map{Key(it.first,it.second)},
        listOf(Key("A","@"),Key("S","#"),Key("D","\$"),Key("F","%"),Key("G","&"),Key("H","-"),Key("J","+"),Key("K","("),Key("L",")"),Key("⌫")),
        listOf(Key("⇧"),Key("Z","*"),Key("X","“"),Key("C","‘"),Key("V",":"),Key("B",";"),Key("N","!"),Key("M","?"),Key("↑"),Key("↵")),
        listOf(Key("fn"),Key("ctrl"),Key("alt"),Key("SPACE",weight=3f),Key("."),Key("←"),Key("↓"),Key("→"))
    )
    private val whiteRows = listOf(
        rows[0],
        rows[1],
        listOf(Key("Z","*"),Key("X","“"),Key("C","‘"),Key("V",":"),Key("SPACE",weight=2f),Key("B",";"),Key("N","!"),Key("M","?"),Key("↵"))
    )
    private val hit = mutableListOf<Pair<RectF,Key>>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply{textAlign=Paint.Align.CENTER;typeface=Typeface.create("sans",Typeface.NORMAL)}
    private var pressed: Key? = null

    override fun onDraw(c: Canvas) {
        super.onDraw(c); hit.clear()
        val portrait=height>width
        val dark=theme==Theme.BLACK_DECK
        c.drawColor(if(dark) Color.rgb(43,45,44) else Color.rgb(238,237,231))
        val top=if(dark) height*(if(portrait).34f else .28f) else 0f
        if(dark) drawDeckControls(c,top,portrait)
        val gap=if(portrait)5f else 9f
        val usableH=height-top-gap*5
        val rowH=if(dark) usableH/4 else (height-gap*4)/3f
        val activeRows = if(dark) rows else whiteRows
        activeRows.forEachIndexed { r,row ->
            val total=10f
            val unit=(width-gap*11)/total
            var x=gap
            row.forEach { k ->
                val w=unit*k.weight
                val y=if(dark)top+gap+r*(rowH+gap) else gap+r*(rowH+gap)
                val rect=RectF(x,y,x+w,y+rowH)
                paint.color=if(k==pressed){if(dark)Color.rgb(28,29,28) else Color.rgb(220,218,211)}else{if(dark)Color.rgb(42,44,43) else Color.rgb(246,244,237)}
                paint.style=Paint.Style.FILL;c.drawRoundRect(rect,if(dark)10f else 4f,if(dark)10f else 4f,paint)
                paint.color=if(dark)Color.BLACK else Color.rgb(190,189,183);paint.style=Paint.Style.STROKE;paint.strokeWidth=if(dark)2f else 1f;c.drawRoundRect(rect,if(dark)10f else 4f,if(dark)10f else 4f,paint)
                text.color=if(dark)Color.rgb(228,230,226) else Color.rgb(67,70,66);text.textSize=minOf(rowH*.31f,w*.28f)
                if(dark){
                    text.textAlign=Paint.Align.CENTER
                    c.drawText(k.label,rect.centerX(),rect.centerY()-((text.descent()+text.ascent())/2),text)
                }else{
                    text.typeface=Typeface.create(Typeface.MONOSPACE,Typeface.NORMAL);text.textAlign=Paint.Align.RIGHT
                    c.drawText(k.label,rect.right-7f,rect.bottom-8f,text)
                }
                if(k.alt.isNotEmpty()){
                    text.color=if(dark)Color.LTGRAY else Color.rgb(232,94,75);text.textSize=rowH*.14f
                    text.textAlign=if(dark)Paint.Align.CENTER else Paint.Align.LEFT
                    c.drawText(k.alt,if(dark)rect.right-w*.2f else rect.left+7f,rect.top+rowH*.22f,text)
                }
                text.typeface=Typeface.create("sans",Typeface.NORMAL);text.textAlign=Paint.Align.CENTER
                hit+=rect to k;x+=w+gap
            }
        }
    }
    private fun drawDeckControls(c:Canvas,top:Float,portrait:Boolean){
        paint.style=Paint.Style.FILL;paint.color=Color.rgb(38,40,39)
        val padW=width*(if(portrait).48f else .44f);val padH=top*.72f;val pad=RectF((width-padW)/2,top*.12f,(width+padW)/2,top*.12f+padH);c.drawRoundRect(pad,8f,8f,paint)
        val radius=minOf(width*(if(portrait).075f else .045f),top*.18f)
        val xs=listOf(width*.1f,width*.23f,width*.77f,width*.9f);val ys=if(portrait)listOf(top*.27f,top*.72f,top*.27f,top*.72f)else List(4){top*.5f}
        val glyphs=listOf("◇","⌜","⌝","✣")
        xs.forEachIndexed{i,x->
            c.drawCircle(x,ys[i],radius,paint)
            text.color=Color.rgb(225,227,223);text.textSize=radius*.72f;text.textAlign=Paint.Align.CENTER
            c.drawText(glyphs[i],x,ys[i]-((text.descent()+text.ascent())/2),text)
        }
    }
    override fun onTouchEvent(e:MotionEvent):Boolean{
        val k=hit.lastOrNull{it.first.contains(e.x,e.y)}?.second
        when(e.action){MotionEvent.ACTION_DOWN->{pressed=k;invalidate()};MotionEvent.ACTION_UP->{if(k==pressed&&k!=null)press(k);pressed=null;invalidate();performClick()};MotionEvent.ACTION_CANCEL->{pressed=null;invalidate()}}
        return true
    }
    override fun performClick():Boolean{super.performClick();return true}
    private fun press(k:Key){val e=target?:return;val s=max(0,e.selectionStart);when(k.label){"⌫"->if(s>0){e.text.delete(s-1,s);e.setSelection(s-1)};"SPACE"->{e.text.insert(s," ");e.setSelection(s+1)};"↵"->{e.text.insert(s,"\n");e.setSelection(s+1)};else->if(k.label.length==1){val v=k.label.lowercase();e.text.insert(s,v);e.setSelection(s+v.length)}}}
}
