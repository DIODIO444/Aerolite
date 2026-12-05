package net.ccbluex.liquidbounce.utils.render

import net.ccbluex.liquidbounce.utils.MinecraftInstance
import net.ccbluex.liquidbounce.utils.client.ClientUtils
import net.minecraft.client.gui.ScaledResolution
import net.minecraft.client.renderer.GlStateManager
import net.minecraft.client.renderer.OpenGlHelper
import net.minecraft.client.renderer.Tessellator
import net.minecraft.client.renderer.vertex.DefaultVertexFormats
import net.minecraft.client.shader.Framebuffer
import net.minecraft.client.shader.ShaderGroup
import net.minecraft.util.ResourceLocation
import org.lwjgl.opengl.GL11
import kotlin.math.ceil

/**
 * Area blur (two directional blurArea passes) with an optional "liquid glass" finish.
 *
 * Performance notes:
 *  - One ShaderGroup per [BlurStyle] is created lazily and shared by every caller; the old
 *    implementation compiled the same "shaders/post/blurArea.json" pipeline twice and kept two
 *    full-resolution framebuffer sets alive, plus a third unused Framebuffer.
 *  - [blur] clips the passes with GL_SCISSOR_TEST to the blurred rectangle (plus the kernel
 *    radius). The passes only ever write inside that rectangle, so the generated image is
 *    identical while fragments outside of it are never shaded.
 *  - [BlurStyle.LIQUID_GLASS] adds one more full-screen pass that bends the blurred image like a
 *    glass slab (edge refraction, chromatic dispersion, fresnel rim); it is scissored the same way.
 */
object BlurUtils : MinecraftInstance() {

    /**
     * Visual style of the blurred region.
     *
     * [NORMAL] is the plain gaussian-ish blur, [LIQUID_GLASS] runs the blurred image through the
     * `liquidGlass` shader, which refracts the border of the rectangle and adds a rim highlight.
     */
    enum class BlurStyle(val displayName: String, internal val pipeline: String, internal val output: String) {
        NORMAL("Normal", "shaders/post/blurArea.json", "result"),
        LIQUID_GLASS("LiquidGlass", "shaders/post/liquidGlass.json", "glass");

        companion object {
            /** All display names, for the `choices(...)` settings. */
            @JvmStatic
            val names: Array<String> get() = values().map { it.displayName }.toTypedArray()

            @JvmStatic
            fun fromName(name: String?): BlurStyle =
                values().firstOrNull { it.displayName.equals(name, ignoreCase = true) } ?: NORMAL
        }
    }

    /** Default style; callers that expose their own setting pass it explicitly. */
    @JvmField
    var style: BlurStyle = BlurStyle.NORMAL

    private class Pipeline(val style: BlurStyle) {
        var group: ShaderGroup? = null
        var output: Framebuffer? = null
        var buffersCreated = false
        var lastFactor = -1
        var lastWidth = -1
        var lastHeight = -1
        var lastX = Float.NaN
        var lastY = Float.NaN
        var lastW = Float.NaN
        var lastH = Float.NaN
        var lastStrength = Float.NaN
        var lastRadius = Float.NaN
        var lastRefraction = Float.NaN
        var lastBgColor = Int.MIN_VALUE
    }

    private val pipelines = HashMap<BlurStyle, Pipeline>()

    private fun pipelineFor(style: BlurStyle): Pipeline = pipelines.getOrPut(style) { Pipeline(style) }

    private fun obtainGroup(pipeline: Pipeline): ShaderGroup? {
        pipeline.group?.let { return it }

        val created = try {
            ShaderGroup(
                mc.textureManager, mc.resourceManager, mc.framebuffer,
                ResourceLocation(pipeline.style.pipeline)
            )
        } catch (throwable: Throwable) {
            // A driver that refuses the extra glass pass must not take the whole frame down.
            ClientUtils.LOGGER.error("Failed to initialise the ${pipeline.style.displayName} blur pipeline", throwable)
            return null
        }

        pipeline.output = created.getFramebufferRaw(pipeline.style.output)
        pipeline.group = created
        return created
    }

    private fun ensureFramebuffers(pipeline: Pipeline, scaleFactor: Int, width: Int, height: Int) {
        if (pipeline.buffersCreated && pipeline.lastFactor == scaleFactor &&
            pipeline.lastWidth == width && pipeline.lastHeight == height
        ) {
            return
        }

        val group = obtainGroup(pipeline)
        if (group == null) {
            pipeline.buffersCreated = false
            return
        }

        try {
            group.createBindFramebuffers(mc.displayWidth, mc.displayHeight)
            pipeline.output = group.getFramebufferRaw(pipeline.style.output)
            pipeline.buffersCreated = pipeline.output != null
        } catch (throwable: Throwable) {
            ClientUtils.LOGGER.error("Failed to create the ${pipeline.style.displayName} blur framebuffers", throwable)
            pipeline.buffersCreated = false
        }

        pipeline.lastFactor = scaleFactor
        pipeline.lastWidth = width
        pipeline.lastHeight = height

        // Recreated framebuffers need every uniform re-applied on the next call.
        pipeline.lastX = Float.NaN
        pipeline.lastStrength = Float.NaN
        pipeline.lastRadius = Float.NaN
        pipeline.lastRefraction = Float.NaN
        pipeline.lastBgColor = Int.MIN_VALUE
    }

    private fun setValues(
        pipeline: Pipeline, strength: Float, x: Float, y: Float, w: Float, h: Float,
        width: Float, height: Float, scaleFactor: Int, cornerRadius: Float, refraction: Float,
        bgColor: Int, force: Boolean = false
    ) {
        if (!force && strength == pipeline.lastStrength && pipeline.lastX == x && pipeline.lastY == y &&
            pipeline.lastW == w && pipeline.lastH == h && pipeline.lastRadius == cornerRadius &&
            pipeline.lastRefraction == refraction && pipeline.lastBgColor == bgColor
        ) {
            return
        }

        pipeline.lastStrength = strength
        pipeline.lastX = x
        pipeline.lastY = y
        pipeline.lastW = w
        pipeline.lastH = h
        pipeline.lastRadius = cornerRadius
        pipeline.lastRefraction = refraction
        pipeline.lastBgColor = bgColor

        val group = pipeline.group ?: return

        // The blur passes work in framebuffer pixels. The glass style samples further outside the
        // rectangle (edge refraction), so its blur region is padded to keep sharp, unblurred
        // pixels from bleeding into the glass.
        val pad = if (pipeline.style == BlurStyle.LIQUID_GLASS) {
            // The bevel refraction reaches ~17px at 100% strength, so a little margin is enough.
            (height * 0.05F + strength * 1.5F).coerceAtMost(height * 0.12F)
        } else {
            0F
        }
        val factor = scaleFactor.coerceAtLeast(1).toFloat()
        val blurX = (x - pad) * factor
        val blurY = (height - y - h - pad) * factor
        val blurW = (w + pad * 2F) * factor
        val blurH = (h + pad * 2F) * factor

        for (i in 0..1) {
            val manager = group.listShaders[i].shaderManager
            manager.getShaderUniform("Radius").set(strength)
            manager.getShaderUniform("BlurXY")[blurX] = blurY
            manager.getShaderUniform("BlurCoord")[blurW] = blurH
        }

        if (pipeline.style == BlurStyle.LIQUID_GLASS) {
            val manager = group.listShaders.getOrNull(2)?.shaderManager ?: return

            // The glass pass works in framebuffer pixels, like the blur passes.
            manager.getShaderUniform("Rect").set(x * factor, (height - y - h) * factor, w * factor, h * factor)
            manager.getShaderUniform("Radius").set(cornerRadius * factor)

            // Same rule as the reference: a bevel of 22% of the short side, clamped to 4..18px.
            manager.getShaderUniform("Thickness").set(
                (minOf(w, h) * 0.22F).coerceIn(4F, 18F) * factor
            )
            manager.getShaderUniform("Refract").set(1.5F)
            manager.getShaderUniform("Refraction").set(refraction.coerceIn(0F, 3F))
            manager.getShaderUniform("Dispersion").set(0.02F)
            manager.getShaderUniform("EdgeHighlight").set(0.08F)
            manager.getShaderUniform("Specular").set(0.35F)
            manager.getShaderUniform("Fresnel").set(0.5F)
            manager.getShaderUniform("Alpha").set(1F)
            manager.getShaderUniform("BgColor").set(
                ((bgColor shr 16) and 0xFF) / 255F,
                ((bgColor shr 8) and 0xFF) / 255F,
                (bgColor and 0xFF) / 255F,
                (((bgColor ushr 24) and 0xFF) / 255F).coerceIn(0F, 1F)
            )
        }
    }

    /**
     * True when the liquid glass pipeline can actually be used, i.e. the caller may paint its
     * panel through the shader instead of drawing a separate (aliased) polygon on top.
     */
    fun canUseGlass(): Boolean {
        if (!OpenGlHelper.isFramebufferEnabled()) {
            return false
        }

        return obtainGroup(pipelineFor(BlurStyle.LIQUID_GLASS)) != null
    }

    fun sizeHasChanged(scaleFactor: Int, width: Int, height: Int): Boolean {
        val pipeline = pipelineFor(style)
        return !pipeline.buffersCreated || pipeline.lastFactor != scaleFactor ||
                pipeline.lastWidth != width || pipeline.lastHeight != height
    }

    /**
     * Restricts the blur passes to the given scaled rectangle plus the kernel footprint.
     * Returns true when a scissor rectangle was enabled and has to be disabled again.
     */
    private fun beginScissor(x: Float, y: Float, w: Float, h: Float, sc: ScaledResolution, radius: Float): Boolean {
        val factor = sc.scaleFactor
        val screenWidth = mc.displayWidth
        val screenHeight = mc.displayHeight

        if (factor <= 0 || screenWidth <= 0 || screenHeight <= 0) {
            return false
        }

        val pad = (ceil(radius.toDouble()).toInt() + 2) * factor
        val left = (x * factor).toInt() - pad
        val bottom = screenHeight - ((y + h) * factor).toInt() - pad
        val right = left + (w * factor).toInt() + pad * 2
        val top = bottom + (h * factor).toInt() + pad * 2

        val clipX = left.coerceAtLeast(0)
        val clipY = bottom.coerceAtLeast(0)
        val clipW = right.coerceAtMost(screenWidth) - clipX
        val clipH = top.coerceAtMost(screenHeight) - clipY

        if (clipW <= 0 || clipH <= 0) {
            return false
        }

        // Nothing to gain when the blur already covers the whole screen.
        if (clipW >= screenWidth && clipH >= screenHeight) {
            return false
        }

        GL11.glEnable(GL11.GL_SCISSOR_TEST)
        GL11.glScissor(clipX, clipY, clipW, clipH)
        return true
    }

    private fun endScissor(active: Boolean) {
        if (active) {
            GL11.glDisable(GL11.GL_SCISSOR_TEST)
        }
    }

    /**
     * Blurs the given rectangle (square corners) and re-draws it, clipped by [triggerMethod].
     *
     * Historically this entry point only ran the shader passes into the pipeline's own framebuffer
     * and never composited them, so it was a no-op for a while. It now behaves like
     * [blurAreaRounded] with a corner radius of zero, which is what the HUD elements expect.
     */
    fun draw(x: Float, y: Float, width: Float, height: Float, radius: Float) {
        blurAreaRounded(x, y, x + width, y + height, 0F, radius, style)
    }

    /* ------------------------------------------------------------------ *
     *  Region blur (Aerolite `me.stars.utils.BlurUtils` port)              *
     *  Used by the HUD elements and TabGUI to blur only the area they      *
     *  cover instead of the whole screen.                                  *
     * ------------------------------------------------------------------ */

    /**
     * Blurs the given rectangle and re-draws it, clipped by [triggerMethod].
     */
    private fun blur(
        posX: Float, posY: Float, posXEnd: Float, posYEnd: Float, blurStrength: Float,
        displayClipMask: Boolean, blurStyle: BlurStyle, cornerRadius: Float, refraction: Float,
        bgColor: Int, triggerMethod: () -> Unit
    ) {
        if (!OpenGlHelper.isFramebufferEnabled()) {
            return
        }

        val x = minOf(posX, posXEnd)
        val y = minOf(posY, posYEnd)
        val x2 = maxOf(posX, posXEnd)
        val y2 = maxOf(posY, posYEnd)

        if (x2 - x <= 0F || y2 - y <= 0F) {
            return
        }

        // blurArea.fsh divides by Radius (1.0 / radius). With radius == 0 that is Infinity, the
        // SCurve weight becomes NaN and the whole region is written as NaN -> pure black.
        // Anything <= 0 therefore used to render as an opaque black mask instead of a blur.
        val radius = if (blurStrength <= 0F) 8F else blurStrength.coerceIn(1F, 30F)

        val sc = ScaledResolution(mc)
        val scaleFactor = sc.scaleFactor
        val width = sc.scaledWidth
        val height = sc.scaledHeight

        var pipeline = pipelineFor(blurStyle)
        var group = obtainGroup(pipeline)
        if (group == null) {
            // Fall back to the plain blur when the glass pipeline is unavailable.
            pipeline = pipelineFor(BlurStyle.NORMAL)
            group = obtainGroup(pipeline) ?: return
        }

        ensureFramebuffers(pipeline, scaleFactor, width, height)
        val result = pipeline.output ?: return
        if (!pipeline.buffersCreated) {
            return
        }

        setValues(
            pipeline, radius, x, y, x2 - x, y2 - y, width.toFloat(), height.toFloat(),
            scaleFactor, cornerRadius, refraction, bgColor
        )

        val scissor = beginScissor(x, y, x2 - x, y2 - y, sc, radius)

        try {
            group.mainFramebuffer.bindFramebuffer(true)
            group.loadShaderGroup(mc.timer.renderPartialTicks)
            mc.framebuffer.bindFramebuffer(true)

            // The glass shader writes its own antialiased coverage into the alpha channel, so it
            // must not be clipped by the hard-edged stencil mask (that mask is what made the
            // rounded corners look stair-stepped and cut off).
            if (pipeline.style != BlurStyle.LIQUID_GLASS) {
                Stencil.write(displayClipMask)
                triggerMethod()

                Stencil.erase(true)
            }

            GlStateManager.enableBlend()
            GlStateManager.blendFunc(770, 771)
            GlStateManager.pushMatrix()
            GlStateManager.colorMask(true, true, true, false)
            GlStateManager.disableDepth()
            GlStateManager.depthMask(false)
            GlStateManager.enableTexture2D()
            GlStateManager.disableLighting()
            GlStateManager.disableAlpha()
            result.bindFramebufferTexture()
            GlStateManager.color(1F, 1F, 1F, 1F)

            val f2 = result.framebufferWidth.toDouble() / result.framebufferTextureWidth.toDouble()
            val f3 = result.framebufferHeight.toDouble() / result.framebufferTextureHeight.toDouble()

            val tessellator = Tessellator.getInstance()
            val worldRenderer = tessellator.worldRenderer
            worldRenderer.begin(7, DefaultVertexFormats.POSITION_TEX_COLOR)
            worldRenderer.pos(0.0, height.toDouble(), 0.0).tex(0.0, 0.0).color(255, 255, 255, 255).endVertex()
            worldRenderer.pos(width.toDouble(), height.toDouble(), 0.0).tex(f2, 0.0).color(255, 255, 255, 255).endVertex()
            worldRenderer.pos(width.toDouble(), 0.0, 0.0).tex(f2, f3).color(255, 255, 255, 255).endVertex()
            worldRenderer.pos(0.0, 0.0, 0.0).tex(0.0, f3).color(255, 255, 255, 255).endVertex()
            tessellator.draw()

            result.unbindFramebufferTexture()
            GlStateManager.enableDepth()
            GlStateManager.depthMask(true)
            GlStateManager.colorMask(true, true, true, true)
            GlStateManager.popMatrix()
            GlStateManager.disableBlend()
        } finally {
            endScissor(scissor)
            Stencil.dispose()
        }

        GlStateManager.enableAlpha()
    }

    /** Blurs a rectangular area (square corners). */
    @JvmOverloads
    fun blurArea(
        x: Float, y: Float, x2: Float, y2: Float, blurStrength: Float,
        blurStyle: BlurStyle = style, refraction: Float = 1F, bgColor: Int = 0
    ) =
        blur(x, y, x2, y2, blurStrength, false, blurStyle, 0F, refraction, bgColor) {
            GlStateManager.enableBlend()
            GlStateManager.disableTexture2D()
            GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0)
            RenderUtils.quickDrawRect(x, y, x2, y2)
            GlStateManager.enableTexture2D()
            GlStateManager.disableBlend()
        }

    /** Blurs a rounded rectangular area. */
    @JvmOverloads
    fun blurAreaRounded(
        x: Float, y: Float, x2: Float, y2: Float, rad: Float, blurStrength: Float,
        blurStyle: BlurStyle = style, refraction: Float = 1F, bgColor: Int = 0
    ) = blur(x, y, x2, y2, blurStrength, false, blurStyle, rad, refraction, bgColor) {
        GlStateManager.enableBlend()
        GlStateManager.disableTexture2D()
        GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0)
        RenderUtils.fastRoundedRect(x, y, x2, y2, rad)
        GlStateManager.enableTexture2D()
        GlStateManager.disableBlend()
    }
}
