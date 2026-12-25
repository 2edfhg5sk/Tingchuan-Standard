// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.auraplayer.lyrics

import android.graphics.*
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.*

/** Keep the Android paragraph shaper for all complex writing systems. Only independent Han
 * cells can physically flap, tilt or breathe by themselves. Coordinates come from the same
 * layout that supplies the selection, translation and line-break metrics. */
internal fun independentCjk(text:String) = text.isNotEmpty() && text.length<=112 && text.all {
    it in '㐀'..'鿿' || it in "，。！？、；：·「」《》… "
}

internal fun cellPulse(cursor:Float, i:Int, width:Float = 1f):Float {
    val t=(1f-abs(cursor-i-.5f)/width.coerceAtLeast(.04f)).coerceIn(0f,1f)
    return t*t*(3f-2f*t)
}

internal fun flapHeight(cursor:Float, i:Int):Float {
    val t=((cursor-i+.28f)/.61f).coerceIn(0f,1f)
    return .56f+.44f*abs(cos(t*3.1415927f))
}

/** A focus treatment uses only the media clock. Pausing or seeking does not create a
 * second timeline. Brushes, the particle buffers and the two paths are owned by this view. */
internal class VersePrint {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND }
    private val type = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface=Typeface.create(Typeface.MONOSPACE,Typeface.BOLD);textAlign=Paint.Align.CENTER
    }
    private val matrix = Matrix()
    private val shape=Path()
    private val grains = FloatArray(1280)
    private val particle = FloatArray(2011) { i -> ((i*6137+137+i*i%9187*293)%27011)/27011f }
    private val honey=0xffffda91.toInt()
    private val snow=0xfffff5dd.toInt()
    private val ocean=0xff91f9ff.toInt()
    private val wine=0xff561d26.toInt()
    private val pitch=0xff160d1c.toInt()
    private fun strip(vararg colors:Long) = LinearGradient(0f,0f,1f,0f,
        IntArray(colors.size){colors[it].toInt()},null,Shader.TileMode.CLAMP)
    private fun glow(color:Int,center:Int) = RadialGradient(0f,0f,1f,
        intArrayOf(center,color,color and 0xffffff),floatArrayOf(0f,.32f,1f),Shader.TileMode.CLAMP)
    private val daylight=glow(0x85ff7919.toInt(),0xffffeab8.toInt())
    private val flare=glow(0xa1ffb45b.toInt(),0xfffff1ce.toInt())
    private val shade=glow(0xe2140e22.toInt(),0xff160716.toInt())
    private val foam=glow(0x841ccefb.toInt(),0xb9d2feff.toInt())
    private val iris=glow(0x953c1cde.toInt(),0xebb88bff.toInt())
    private val enamel=strip(0xff536277,0xff344359,0xff2d3648,0xff11182a,0xff202a42)
    private val litEnamel=strip(0xfffff7c1,0xffffd483,0xffffaf55,0xffec7837,0xfffeaf5b)
    private val linen=strip(0xffffd48c,0xfffce6c8,0xfffcf0d6,0xfff6d7b0,0xffe2b48b)
    private val letterpress=strip(0xff822f23,0xff471628,0xff1b1528,0xff211627,0xff782f20)
    private val foil=strip(0xffffe7ae,0xfffffbec,0xffffb356,0xffd07131,0xffffde8a)
    private val prism=strip(0x003821d4,0x598b63ff,0xe7ebaeff,0xffe9ffff,0xff6feaff,0x614c80ff,0x003925a1)
    private val petal=strip(0x0035249e,0x8b7555ff,0xebffa5ec,0xc2acf8ff,0x0021dbfc)
    private val wash=strip(0x0015232b,0xa3112932,0xb3042631,0x8b152d3d,0x00214a53)
    private val bubble=RadialGradient(-.26f,-.35f,1.44f,intArrayOf(0x08aafbff,0x14f0c8ff,0x5e73d2ff,
        0xccefb8ff.toInt(),0x6d87eaff),floatArrayOf(0f,.49f,.78f,.908f,1f),Shader.TileMode.CLAMP)

    private fun pigment(color:Int,alpha:Float){
        p.shader=null;p.style=Paint.Style.FILL;p.color=color
        p.alpha=(alpha*255f).roundToInt().coerceIn(0,255)
    }
    private fun brush(g:Shader,x:Float,y:Float,length:Float,alpha:Float,vertical:Boolean=false) {
        matrix.setScale(length,1f)
        if(vertical)matrix.postRotate(90f)
        matrix.postTranslate(x,y);g.setLocalMatrix(matrix)
        pigment(Color.WHITE,alpha);p.shader=g
    }
    private fun bloom(c:Canvas,shader:Shader,x:Float,y:Float,w:Float,h:Float,a:Float){
        if (a<=.009f || w<=0f || h<=0f) return
        val k=c.save();c.translate(x,y);c.scale(w,h)
        pigment(Color.WHITE,a);p.shader=shader;c.drawCircle(0f,0f,1f,p);p.shader=null
        c.restoreToCount(k)
    }
    private fun points(c:Canvas,n:Int,color:Int,alpha:Float,diameter:Float){
        if(n==0 || alpha<=.009f)return
        pigment(color,alpha);p.strokeWidth=diameter.coerceAtLeast(1f)
        c.drawPoints(grains,0,n,p)
    }

    /** Draw an illuminated clamshell for each cell, keeping connected scripts on one plate.
     * The clock rail is rendered separately and remains fixed for both singers. */
    private fun board(c:Canvas,layout:StaticLayout,xs:FloatArray,n:Int,pen:Float,visible:Float,cells:Boolean){
        val em=layout.paint.textSize
        val l=layout.getLineLeft(n);val r=layout.getLineRight(n)
        val y=(layout.getLineTop(n)+layout.getLineBottom(n))*.5f
        val h=(layout.getLineBottom(n)-layout.getLineTop(n))*.5f
        val from=layout.getLineStart(n);val to=layout.getLineEnd(n)
        val pad=em*.24f
        val top=y-h-(if(n==0)pad*.42f else 0f)
        val bottom=y+h+(if(n==layout.lineCount-1)pad*.42f else 0f)
        pigment(0xff050b18.toInt(),visible*.57f)
        c.drawRoundRect(l-pad,top+.117f*em,r+pad,bottom+.14f*em,.174f*em,.174f*em,p)
        pigment(0xff96b4cc.toInt(),visible*.79f)
        c.drawRoundRect(l-pad,top-.04f*em,r+pad,bottom,.174f*em,.174f*em,p)
        pigment(0xff091323.toInt(),visible)
        c.drawRoundRect(l-pad,top,r+pad,bottom,.159f*em,.159f*em,p)
        val step=if(cells)1 else max(1,to-from)
        for(i in from until to step step){
            val left=if(cells) xs[i] else l
            val right=if(cells && i+1<to)xs[i+1] else r
            val hot=if(cells)cellPulse(pen,i,.93f)else 0f
            val hinge=if(cells)flapHeight(pen,i) else 1f
            val w=right-left
            if (w<em*.095f)continue
            val u=left+em*.031f;val v=right-em*.031f
            val cap=(h-.026f*em)*hinge
            val k=c.save()
            if(hinge<1f)c.scale(1f,hinge,(left+right)*.5f,y)
            brush(enamel,u,y-h,2*h,visible,true)
            c.drawRoundRect(u,y-h+.026f*em,v,y+h-.026f*em,.071f*em,.071f*em,p)
            if(hot>.005f){
                brush(litEnamel,u,y-h,2*h,visible*hot,true)
                c.drawRoundRect(u,y-h+.026f*em,v,y+h-.026f*em,.071f*em,.071f*em,p)
            }
            pigment(0xff000510.toInt(),visible*.81f);p.strokeWidth=.044f*em
            c.drawLine(u,y,v,y,p)
            pigment(0xffbfd2ed.toInt(),.63f*visible);p.strokeWidth=em*.021f
            c.drawLine(u+.057f*em,y-h+.038f*em,v-.057f*em,y-h+.038f*em,p)
            c.restoreToCount(k)
            if(cells){
                pigment(if(hot>.3f) snow else 0xff75839d.toInt(),visible*.74f)
                c.drawCircle(u,y,.039f*em,p);c.drawCircle(v,y,.039f*em,p)
            }
            if(hot>.02f)bloom(c,daylight,(u+v)*.5f,y-cap,em*.87f,em*.216f,hot*.86f*visible)
        }
        val forward=layout.getParagraphDirection(n)>0
        val px=if(forward)r+pad*.48f else l-pad*.48f
        for(j in -1..1){
            val on=(if(forward)pen-from else to-pen)/max(1,to-from)
            pigment(if(on*3f>j+1)honey else 0xff48506b.toInt(),visible)
            c.drawCircle(px,y+j*.143f*em,.046f*em,p)
        }
    }

    /** A warm, die-cut paper band around the index. Its punch window travels along the
     * actual grooves, and the press mark is clipped to this piece of paper only. */
    private fun recordLabel(c:Canvas,l:Float,r:Float,em:Float,h:Float,a:Float,reverse:Boolean,number:String,ratio:Float){
        val sign=if(reverse)-1f else 1f
        val start=if(reverse)r else l
        val length=r-l+em*.47f
        val save=c.save();c.translate(start,0f);c.scale(sign,1f)
        val x=-em*.845f
        val y=h*.5f
        val radius=em*.837f
        val top=min(-.161f*em,y-radius)
        val bottom=h-top
        val edge=length-em*.069f
        val corner=.122f*em
        shape.rewind();shape.moveTo(x,top);shape.lineTo(edge-corner,top)
        shape.quadTo(edge,top,edge,top+corner)
        shape.lineTo(edge,bottom-corner);shape.quadTo(edge,bottom,edge-corner,bottom)
        shape.lineTo(x,bottom)
        shape.cubicTo(x-radius*1.099f,bottom,x-radius*1.099f,top,x,top);shape.close()
        val sh=c.save();c.translate(.042f*em,.112f*em)
        pigment(pitch,.66f*a);c.drawPath(shape,p);c.restoreToCount(sh)
        brush(linen,x,top,edge-x,a);c.drawPath(shape,p)
        val k=c.save();c.clipPath(shape)
        pigment(0xffad4435.toInt(),a)
        c.drawRect(x-radius,top,-.2f*em,bottom,p)
        pigment(0xff441e25.toInt(),a*.87f)
        c.drawRect(-.252f*em,top,-.195f*em,bottom,p)
        c.drawRect(edge-.193f*em,top,edge-.15f*em,bottom,p)
        pigment(wine,.22f*a);p.strokeWidth=.021f*em
        for (j in 0..2)c.drawLine(0f,bottom-em*(.038f+.047f*j),edge,bottom-em*(.038f+.047f*j),p)
        var count=0
        for(j in 0..162){
            grains[count++]=x+particle[j]*(length-x)
            grains[count++]=top+particle[j+332]*(bottom-top)
        }
        points(c,count,0xff724832.toInt(),a*.26f,em*.022f)
        pigment(0xff963825.toInt(),a*.98f)
        c.drawRect(-.17f*em,bottom-.093f*em,(r-l)*ratio,bottom-.016f*em,p)
        c.restoreToCount(k)
        pigment(0xff421426.toInt(),.88f*a);c.drawCircle(x,y,em*.568f,p)
        pigment(snow,.75f*a);p.style=Paint.Style.STROKE;p.strokeWidth=em*.027f
        c.drawCircle(x,y,em*.517f,p)
        p.strokeWidth=em*.058f;p.color=honey;p.alpha=(a*250).toInt()
        val rad=.606f*em
        c.drawArc(x-rad,y-rad,x+rad,y+rad,-90f,ratio*360f,false,p)
        val theta=(ratio-.25f)*6.2831853f
        pigment(snow,a);c.drawCircle(x+cos(theta)*rad,y+sin(theta)*rad,.073f*em,p)
        c.translate(x,y);c.scale(sign,1f)
        small.textSize=em*when {number.length>3->.287f;number.length>2->.377f;else->.474f}
        small.color=snow;small.alpha=(a*255).roundToInt().coerceIn(0,255)
        c.drawText(number,0f,-(small.ascent()+small.descent())*.5f,small)
        c.restoreToCount(save)
    }

    /** A physical occultation: a hot rim under the moving letter and a narrow lens streak.
     * Gold dust is sampled from an actual small coverage map of the shaped glyphs. */
    private fun eclipse(c:Canvas,left:Float,right:Float,cy:Float,pen:Float,em:Float,a:Float,clock:Float,noise:GlyphSand?,rtl:Boolean){
        val w=right-left
        val dir=if(rtl)-1f else 1f
        val k=c.save();c.translate(pen,cy);c.scale(dir,1f)
        bloom(c,shade,0f,0f,w*.73f+em,1.144f*em,.53f*a)
        bloom(c,daylight,0f,0f,em*1.89f,em*1.45f,.92f*a)
        val radius=.824f*em
        pigment(honey,.79f*a);c.drawCircle(0f,0f,radius,p)
        pigment(0xff311123.toInt(),.965f*a);c.drawCircle(-.058f*em,-.027f*em,radius*.984f,p)
        val theta=clock*1.46f
        val x=cos(theta)*radius
        val y=sin(theta)*radius
        bloom(c,flare,x,y,.61f*em,.335f*em,a)
        bloom(c,flare,x,y,2.69f*em,.032f*em,a)
        pigment(snow,a);c.drawCircle(x,y,.065f*em,p)
        c.restoreToCount(k)
        if(noise!=null) {
            val dots=noise.ink
            for(group in 0..2){
                var count=0
                var j=group*2
                while(j<dots.size-1 && count<grains.size-1){
                    val d=(dots[j]-pen)*dir/em
                    if (d in -1.15f..2.44f) {
                        val r=particle[(j+153)%2011]
                        val k=((clock*(.47f+.224f*r)+particle[j%2011])%1f)
                        val reach=k*k*max(0f,1f-abs(d-.32f)*.5f)
                        grains[count++]=dots[j]+dir*em*reach*(1.16f+1.9f*r)
                        grains[count++]=dots[j+1]-em*reach*(.4f+1.18f*particle[(j+56)%2011]+.21f*sin(j+clock*1.35f))
                    }
                    j+=6
                }
                points(c,count,if(group==0)snow else if(group==1)honey else 0xffef8a3b.toInt(),
                    (.87f-group*.15f)*a,em*(.028f+group*.008f))
            }
        }
        // A thin slipstream of backlit grains bends with the dune, not the baseline.
        for(b in 0..2){
            var count=0
            for(i in 0..82){
                val t=(particle[i+b*132]+clock*(.166f+particle[78+i]*.103f))%1f
                val h=sin(3.1415927f*t)
                val along=(-.9f+2.1f*t)*max(w*.66f,em*3f)
                grains[count++]=(right+left)*.5f+along*dir
                grains[count++]=cy+em*(.596f+.319f*sin(t*5.4f+clock*.71f+b*.5f)+(.11f+.29f*b)*h*(particle[i+332]-.5f))
            }
            points(c,count,if(b==0)honey else 0xffff7f2b.toInt(),a*(.76f-.16f*b),em*(.027f+b*.006f))
        }
    }

    private fun ocean(c:Canvas,left:Float,right:Float,cy:Float,pen:Float,em:Float,a:Float,clock:Float){
        bloom(c,iris,pen,cy,2.68f*em,1.48f*em,a*.6f)
        bloom(c,foam,pen,cy,1.52f*em,1.04f*em,a*.82f)
        for(i in 0..15){
            val u=(clock*(.23f+particle[i]*.24f)+particle[i+172])%1f
            val r=em*(.034f+.142f*particle[i+320])*sin(3.14159f*u)
            if(r<.009f*em)continue
            val x=left+particle[i+8]*(right-left)+.337f*em*sin(i+u*3.7f)
            val y=cy-em*(.24f+1.55f*u)
            val v=c.save();c.translate(x,y);c.scale(r,r)
            pigment(Color.WHITE,a*.82f);p.shader=bubble;c.drawCircle(0f,0f,1f,p)
            pigment(0xffbcfbff.toInt(),a*.71f);p.style=Paint.Style.STROKE;p.strokeWidth=.069f
            c.drawCircle(0f,0f,.973f,p);p.color=Color.WHITE;p.alpha=(a*232).toInt();p.strokeWidth=.169f
            c.drawArc(-.75f,-.77f,.75f,.74f,208f,51f,false,p)
            c.restoreToCount(v)
        }
        // The lit bell curls over the active word, while its sheer arms trail behind.
        val breath=.5f+.5f*cos(clock*3.241f)
        val k=c.save();c.translate(pen,cy-em*(.095f+.078f*breath));c.scale(em,em)
        for(i in 0..2){
            shape.rewind();shape.moveTo(-.64f,-.08f)
            val r=.67f+i*.105f+.085f*breath
            shape.cubicTo(-.59f,-r*1.33f,.56f,-r*1.47f,.661f,-.053f)
            shape.cubicTo(.29f,-r*.78f,-.35f,-r*.58f,-.64f,-.08f)
            brush(petal,-.82f,-.75f,1.61f,a*(.641f-.134f*i));c.drawPath(shape,p)
        }
        for(i in 0..4){
            val x=-.463f+i*.221f
            val end=x-.25f+.241f*sin(clock*2.47f+i)
            val y=.63f+.29f*particle[i+44]
            shape.rewind();shape.moveTo(x,.19f)
            shape.cubicTo(x+.172f,.59f,end-.25f,.62f,end,y)
            shape.cubicTo(end-.093f,.628f,x+.168f,.618f,x+.063f,.18f)
            pigment(if(i%2==0)ocean else 0xffffaff5.toInt(),a*.73f);c.drawPath(shape,p)
        }
        c.restoreToCount(k)
    }

    private fun trail(c:Canvas,l:Float,r:Float,cy:Float,pen:Float,em:Float,a:Float,clock:Float,dir:Float){
        val save=c.save();c.translate(pen,cy);c.scale(dir*em,em)
        val length=((r-l)/em).coerceIn(2.4f,8.2f)
        val tail=-length*.873f
        val flutter=.137f*sin(clock*3.15f)
        bloom(c,iris,-1.3f,.26f,3.78f,1.04f,.74f*a)
        bloom(c,foam,0f,-.13f,1.4f,1.09f,a*.88f)
        for (j in 0..4){
            val phase=clock*1.98f+j*1.33f
            val peak=.31f+.29f*sin(phase)
            val width=.201f+.186f*particle[7+j]
            val tip=.532f+.2f*cos(phase)
            shape.rewind();shape.moveTo(tail,-.24f+peak)
            shape.cubicTo(tail*.69f,.93f+peak*1.21f,-1.062f,.189f+peak,0f,flutter-.071f)
            shape.cubicTo(.57f,flutter-.28f,1.119f,-tip,2.83f,-.756f-.645f*peak)
            shape.cubicTo(1.19f,-tip+width,.53f,flutter-.11f,0f,flutter-.071f)
            shape.cubicTo(-1.07f,.28f+peak,tail*.6f,.44f+peak,tail,peak-.24f)
            brush(if(j%2==0)prism else petal,tail,0f,2.83f-tail,a*(.771f-.088f*j))
            c.drawPath(shape,p)
        }
        for(j in 0..2){
            var count=0
            for(i in 0..28){
                val u=(particle[i+151*j]+clock*(.461f+.21f*particle[i]))%1f
                grains[count++]=-length*u
                grains[count++]=.64f*sin(3.14f*u)-.167f+u*particle[38+i]*.93f+.088f*j*sin(clock*2.51f+i)
            }
            pigment(if(j==1)ocean else 0xffffd6ff.toInt(),a*(.86f-.215f*j));p.strokeWidth=.043f+.013f*j
            c.drawPoints(grains,0,count,p)
        }
        bloom(c,foam,.23f,flutter-.136f,2.2f,.042f,a)
        c.restoreToCount(save)
    }

    fun before(c:Canvas,kind:VerseComposition,layout:StaticLayout,xs:FloatArray,line:LyricLine,
               label:String,opposite:Boolean,cells:Boolean,sand:GlyphSand?,ms:Int,a:Float,clock:Float,gutter:Float){
        if(a<.015f || line.text.isEmpty())return
        val em=layout.paint.textSize
        if (em<1f)return
        val cursor=traceCursor(line,ms)
        val progress=cursor/line.text.length
        val ch=cursor.toInt().coerceIn(0,line.text.lastIndex)
        val active=layout.getLineForOffset(ch)
        var l=Float.MAX_VALUE;var r=Float.MIN_VALUE
        for(n in 0 until layout.lineCount){
            val left=layout.getLineLeft(n);val right=layout.getLineRight(n)
            val rtl=layout.getParagraphDirection(n)<0
            val cy=(layout.getLineTop(n)+layout.getLineBottom(n))*.5f
            l=min(l,left);r=max(r,right)
            if(right-left<.1f)continue
            when(kind){
                VerseComposition.STOPS -> board(c,layout,xs,n,cursor,a,cells)
                VerseComposition.POEM -> calligraphicWash(c,left-em*.426f,cy,right-left+em*.85f,em,a,.37f+progress,false)
                else -> Unit
            }
            if(n!=active)continue
            val end=layout.getLineEnd(n)
            val xb=if(ch+1<end)xs[ch+1] else if(rtl) left else right
            val x=(xs[ch]+(xb-xs[ch])*(cursor-ch)).coerceIn(left,right)
            val envelope=a*wrapEnvelope(cursor,layout.getLineStart(n),end,line.text.length)
            when(kind){
                VerseComposition.CASCADE -> trail(c,left,right,cy,x,em,envelope,clock,if(rtl)-1f else 1f)
                VerseComposition.CORONA -> eclipse(c,left,right,cy,x,em,envelope,clock,sand,rtl)
                VerseComposition.FLOAT -> ocean(c,left,right,cy,x,em,envelope,clock)
                VerseComposition.POEM -> {
                    bloom(c,flare,x,cy+.449f*em,em*.482f,em*.137f,envelope)
                    pigment(honey,envelope*.92f);c.drawOval(x-.12f*em,cy+.452f*em,x+.095f*em,cy+.493f*em,p)
                }
                else -> Unit
            }
        }
        if(kind==VerseComposition.TRACKS && r>l)recordLabel(c,l,r,min(em,gutter*.875f).coerceAtLeast(1f),layout.height.toFloat(),a,opposite,label,progress)
    }

    /** A broken edge, a darker pool of ink and dry flecks. All parts share one pen path. */
    fun calligraphicWash(c:Canvas,x:Float,y:Float,length:Float,em:Float,a:Float,progress:Float,vertical:Boolean){
        if(a<.012f || em<1f)return
        val save=c.save();c.translate(x,y);if(vertical)c.rotate(90f)
        val right=length*(.621f+.356f*min(progress,1f))
        val wobble=em*.078f
        val wide=em*(if(vertical).702f else .625f)
        for(j in 0..2){
            val start=-.215f*em*particle[j+29]
            shape.rewind();shape.moveTo(start,.04f*em)
            for(i in 0..21) {
                val u=i/21f
                val v=particle[i+j*68]
                val dx=right*u+(if(i<3)-1f else 1f)*wobble*v
                val taper=(.66f+.37f*sin(3.14159f*u))
                shape.lineTo(dx,-wide*taper+(v-.38f)*wobble*1.7f)
            }
            for(i in 24 downTo 0){
                val u=i/24f
                val v=particle[i+348+j*18]
                shape.lineTo(u*right+v*em*.24f,wide*(.74f+.22f*sin(3.14f*u))+wobble*(v-.64f)*1.44f)
            }
            shape.close()
            brush(wash,0f,0f,right+.22f*em,a*(.67f-j*.1f));c.drawPath(shape,p)
        }
        for(i in 0..25){
            val pos=right*particle[i+38]
            val side=if(i%2==0)1 else -1
            val v=(.53f+particle[i+212]*.18f)*em*side
            pigment(if(i%4==0)honey else 0xff19313b.toInt(),(.23f+.48f*particle[73+i])*a)
            c.drawOval(pos,v,pos+em*(.066f+particle[i+125]*.463f),v+em*(.012f+particle[i+92]*.031f),p)
        }
        c.restoreToCount(save)
    }

    /** Individually typeset Han glyphs get the performance of their material. The same
     * StaticLayout bounds and clock are used for ordinary LRC and syllable-timed lines. */
    fun drawCells(c:Canvas,kind:VerseComposition,line:LyricLine,layout:StaticLayout,xs:FloatArray,
                  ms:Int,alpha:Float,clock:Float,emphasis:Float):Boolean {
        if(kind==VerseComposition.POEM || kind==VerseComposition.ORIGINAL || line.text.isEmpty())return false
        val em=layout.paint.textSize
        if(em<1f)return false
        val cursor=traceCursor(line,ms)
        type.set(layout.paint);type.shader=null;type.clearShadowLayer()
        type.style=Paint.Style.FILL
        fun ink(color:Int,opacity:Float){
            type.color=color;type.alpha=(alpha*opacity*255f).roundToInt().coerceIn(0,255)
        }
        for(n in 0 until layout.lineCount){
            val start=layout.getLineStart(n);val end=layout.getLineEnd(n)
            val baseline=layout.getLineBaseline(n).toFloat()
            val cy=(layout.getLineTop(n)+layout.getLineBottom(n))*.5f
            val right=layout.getLineRight(n)
            if(kind==VerseComposition.CORONA || kind==VerseComposition.TRACKS){
                brush(if(kind==VerseComposition.TRACKS)letterpress else foil,0f,cy-.51f*em,em,1f,true)
            }
            for(i in start until end){
                val left=xs[i]
                val middle=(left+if(i+1<end)xs[i+1] else right)*.5f
                val focus=cellPulse(cursor,i,1.056f)*emphasis
                val sung=(cursor-i+.13f).coerceIn(0f,1f)
                val save=c.save()
                var base=baseline
                type.shader=null;type.clearShadowLayer()
                when(kind){
                    VerseComposition.STOPS -> {
                        val hot=cellPulse(cursor,i,.93f)
                        val height=flapHeight(cursor,i)
                        c.scale(.902f,.913f*height,middle,cy)
                        val color=if(hot>.43f) 0xff162137.toInt() else if(sung>.42f)honey else 0xffeff7ff.toInt()
                        ink(color,if(sung>.42f || hot>.26f)1f else .767f)
                    }
                    VerseComposition.TRACKS -> {
                        ink(wine,.718f+.282f*sung)
                        type.shader=if(focus>.43f)null else letterpress
                        if(focus>.43f) ink(0xffa62921.toInt(),1f)
                        c.scale(1f+.039f*focus,1f+.097f*focus,middle,cy)
                    }
                    VerseComposition.CORONA -> {
                        // Print a bronze rim under the unsung shadow and travel across it with the sun.
                        base-=em*.069f*focus
                        c.scale(1f+.074f*focus,1f+.074f*focus,middle,cy)
                        ink(0xffffc773.toInt(),.92f)
                        type.style=Paint.Style.STROKE;type.strokeWidth=.03f*em
                        c.drawTextRun(line.text,i,i+1,start,end,left,base,false,type)
                        type.style=Paint.Style.FILL
                        ink(0xff442030.toInt(),.91f)
                        c.drawTextRun(line.text,i,i+1,start,end,left,base,false,type)
                        ink(Color.WHITE,.62f+.38f*max(sung,focus))
                        type.shader=if(focus>.63f)null else foil
                        if(focus>.2f)type.setShadowLayer(.127f*em,0f,0f,0xecffba58.toInt())
                    }
                    VerseComposition.FLOAT -> {
                        val u=i*.785f-clock*2.34f
                        base+=em*(.147f*sin(u)-.143f*focus)
                        c.rotate(5.8f*cos(u),middle,cy)
                        c.scale(.985f+.153f*focus,1f+.206f*focus,middle,cy)
                        ink(0xffa66cff.toInt(),.53f)
                        c.drawTextRun(line.text,i,i+1,start,end,left+.014f*em,base+.079f*em,false,type)
                        ink(if(focus>.38f)0xffffeaff.toInt() else if(sung>.7f)ocean else 0xffd8e9ff.toInt(),.72f+.28f*max(focus,sung))
                        type.setShadowLayer(em*(.086f+.197f*focus),0f,0f,if(focus>.38f)0xffee9dff.toInt() else 0xd147c7ff.toInt())
                    }
                    VerseComposition.CASCADE -> {
                        val wave=cellPulse(cursor,i,1.88f)
                        base-=em*(.14f*wave+.032f*sung)
                        c.rotate(-5.3f*wave,middle,cy)
                        c.scale(1f+.092f*focus,1f+.158f*focus,middle,cy)
                        if(wave>.06f)for(j in 3 downTo 1){
                            ink(if(j==1)0xff74dcff.toInt() else 0xffc075ff.toInt(),wave*(.62f-.145f*j))
                            c.drawTextRun(line.text,i,i+1,start,end,left-em*.088f*j,base+em*.089f*j,false,type)
                        }
                        ink(if(focus>.37f)Color.WHITE else if(sung<.23f)0xffbfd2f2.toInt() else if(i%4<2)0xffddaaff.toInt() else ocean,
                            .684f+.316f*max(sung,focus))
                        type.setShadowLayer(em*(.078f+.137f*focus),0f,0f,0xc360deff.toInt())
                    }
                    else -> Unit
                }
                c.drawTextRun(line.text,i,i+1,start,end,left,base,false,type)
                c.restoreToCount(save)
            }
        }
        type.shader=null;type.clearShadowLayer()
        return true
    }
}

/** Compact samples from glyph coverage, created once on the layout worker. A short line
 * takes a few hundred coordinate pairs. No bitmap, pixel readback or random walk per frame. */
internal class GlyphSand(val ink:FloatArray) {
    companion object {
        fun sample(layout:StaticLayout):GlyphSand? {
            val w=layout.width;val h=layout.height
            if (w<=0 || h<=0 || layout.text.isBlank()) return null
            val factor=min(1f,min(224f/w,88f/h))
            val iw=ceil(w*factor).toInt().coerceAtLeast(1)
            val ih=ceil(h*factor).toInt().coerceAtLeast(1)
            val mask=Bitmap.createBitmap(iw,ih,Bitmap.Config.ARGB_8888)
            val draw=Canvas(mask);draw.scale(factor,factor);layout.draw(draw)
            val pixels=IntArray(iw*ih)
            mask.getPixels(pixels,0,iw,0,0,iw,ih)
            val dots=sampledInk(pixels,iw,factor)
            return if(dots.isEmpty())null else GlyphSand(dots)
        }
    }
}

internal fun sampledInk(pixels:IntArray,width:Int,scale:Float):FloatArray {
    if (width<1 || scale<=0f || pixels.isEmpty()) return FloatArray(0)
    val count=pixels.count{(it ushr 24)>99}
    val size=min(count,1060)
    if(size==0)return FloatArray(0)
    val points=FloatArray(2*size)
    var n=0;var kept=0
    for(i in pixels.indices) {
        if((pixels[i] ushr 24)<=99)continue
        n+=size
        if(n<count)continue
        n-=count
        points[kept++]=(i%width+.5f)/scale
        points[kept++]=(i/width+.5f)/scale
    }
    return points
}
