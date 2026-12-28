package libri.app.page

import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import libri.app.platform.Device
import libri.app.shell.CrashLog
import libri.engine.layout.HitTest

/**
 * A leaf that curls while a voice reads: its picture is made at rest, all in ink, so what is not read yet is made faint as
 * the picture is drawn, its paper mixed in as [VoicePainter] lays it over a page at rest. Main thread.
 */
internal class FaintLeaf {
    private val shader: RuntimeShader? =
        if (!Device.inkAllowed) null
        else try { RuntimeShader(MIX) } catch (e: RuntimeException) { CrashLog.step("faint leaf: ${e.message}"); null }
    private var paper: BitmapShader? = null

    /**
     * What is not read begins at `edge` (px of the view), `air` past its word; `far` of the `paper` on `color` lies over it. A
     * `mirrored` leaf's picture is made mirrored.
     */
    fun set(edge: HitTest.Edge, air: Float, far: Float, width: Int, mirrored: Boolean, color: Int, paper: BitmapShader?) {
        val s = shader ?: return
        s.setFloatUniform("row", if (edge.left) edge.x - air else edge.x + air, edge.top, edge.foot)
        s.setFloatUniform("toLeft", if (edge.left) 1f else 0f)
        s.setFloatUniform("far", far)
        s.setFloatUniform("mirror", if (mirrored) width.toFloat() else 0f)
        s.setFloatUniform("textured", if (paper != null) 1f else 0f)
        s.setColorUniform("color", color)
        this.paper = paper
    }

    /** `picture` with that part faint; null where the shader does not run: the leaf is then all in ink. */
    fun over(picture: BitmapShader): Shader? = shader?.apply {
        setInputShader("leaf", picture)
        setInputShader("paper", paper ?: picture)
    }

    private companion object {
        const val MIX = """
            uniform shader leaf;
            uniform shader paper;
            layout(color) uniform half4 color;
            uniform float3 row;
            uniform float toLeft;
            uniform float far;
            uniform float mirror;
            uniform float textured;
            half4 main(float2 p) {
                half4 ink = leaf.eval(p);
                float2 q = mirror > 0.0 ? float2(mirror - p.x, p.y) : p;
                bool beside = toLeft > 0.5 ? q.x < row.x : q.x > row.x;
                if (q.y < row.y || (q.y < row.z && !beside)) { return ink; }
                half4 grain = textured > 0.5 ? paper.eval(q) : half4(0.0);
                return half4(mix(ink.rgb, grain.rgb + color.rgb * (1.0 - grain.a), half(far)), 1.0);
            }
        """
    }
}
