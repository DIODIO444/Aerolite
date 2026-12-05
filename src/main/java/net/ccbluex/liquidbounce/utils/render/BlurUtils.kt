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
 * Area blur with an optional liquid glass finish.
 *
 * One pipeline for every style: two separable blur passes followed by a composite pass that owns
 * the rounded-rect SDF. "Normal" simply drives the composite with all optics turned off, so the
 * plain blur gets the same antialiased edge without the stencil buffer — the old stencil path had
 * to clear the whole stencil buffer and draw an extra mask rectangle for every call.
 *
 * Cost control:
 *  - only one ShaderGroup is ever created and its framebuffers are rebuilt only on resize
 *  - every pass is clipped with GL_SCISSOR_TEST to the blurred rectangle plus the kernel radius
 *  - uniforms are only uploaded when their value actually changed
 *  - rectangles smaller than a few pixels are skipped entirely
 */
object BlurUtils : MinecraftInstance() {

    /**
     * Visual style of the blurred region.
     *
     * [NORMAL] is the plain blur, [LIQUID_GLASS] runs the same pipeline with refraction,
     * dispersion, a panel body colour and the edge lighting enabled.
     */
    enum class BlurStyle(val displayName: String) {
        NORMAL("Normal"),
        LIQUID_GLASS("LiquidGlass");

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

    private const val PIPELINE = "shaders/post/liquidGlass.json"
    private const val OUTPUT_TARGET = "glass"

    private var shaderGroup: ShaderGroup? = null
    private var outputBuffer: Framebuffer? = null

    private var buffersCreated = false
    private var lastFactor = -1
    private var lastWidth = -1
    private var lastHeight = -1

    // Cached uniform state, so unchanged frames do not touch the shader at all.
    private var lastStyle: BlurStyle? = null
    private var lastStrength = Float.NaN
    private var lastX = Float.NaN
    private var lastY = Float.NaN
    private var lastW = Float.NaN
    private var lastH = Float.NaN
    private var lastRadius = Float.NaN
    private var lastRefraction = Float.NaN
    private var lastBgColor = Int.MIN_VALUE

    private var scaledResolution: ScaledResolution? = null
    private var scaledDisplayWidth = -1
    private var scaledDisplayHeight = -1
    private var scaledGuiScale = -1

    /** [ScaledResolution] rebuilt only when the window or GUI scale changes. */
    private fun scaled(): ScaledResolution {
        val cached = scaledResolution
        if (cached != null && scaledDisplayWidth == mc.displayWidth &&
            scaledDisplayHeight == mc.displayHeight && scaledGuiScale == mc.gameSettings.guiScale
        ) {
            return cached
        }

        val created = ScaledResolution(mc)
        scaledResolution = created
        scaledDisplayWidth = mc.displayWidth
        scaledDisplayHeight = mc.displayHeight
        scaledGuiScale = mc.gameSettings.guiScale
        return created
    }

    private fun obtainGroup(): ShaderGroup? {
        shaderGroup?.let { return it }

        val created = try {
            ShaderGroup(
                mc.textureManager, mc.resourceManager, mc.framebuffer,
                ResourceLocation(PIPELINE)
            )
        } catch (throwable: Throwable) {
            ClientUtils.LOGGER.error("Failed to initialise the blur pipeline", throwable)
            return null
        }

        outputBuffer = created.getFramebufferRaw(OUTPUT_TARGET)
        shaderGroup = created
        return created
    }

    private fun ensureFramebuffers(scaleFactor: Int, width: Int, height: Int): ShaderGroup? {
        val group = obtainGroup() ?: return null

        if (buffersCreated && lastFactor == scaleFactor && lastWidth == width && lastHeight == height) {
            return group
        }

        try {
            group.createBindFramebuffers(mc.displayWidth, mc.displayHeight)
            outputBuffer = group.getFramebufferRaw(OUTPUT_TARGET)
            buffersCreated = outputBuffer != null
        } catch (throwable: Throwable) {
            ClientUtils.LOGGER.error("Failed to create the blur framebuffers", throwable)
            buffersCreated = false
        }

        lastFactor = scaleFactor
        lastWidth = width
        lastHeight = height

        // Recreated framebuffers need every uniform re-applied on the next call.
        lastX = Float.NaN
        lastStrength = Float.NaN
        lastStyle = null
        lastBgColor = Int.MIN_VALUE

        return if (buffersCreated) group else null
    }

    private fun setValues(
        group: ShaderGroup, blurStyle: BlurStyle, strength: Float, x: Float, y: Float, w: Float, h: Float,
        width: Float, height: Float, scaleFactor: Int, cornerRadius: Float, refraction: Float, bgColor: Int
    ) {
        if (blurStyle == lastStyle && strength == lastStrength && lastX == x && lastY == y &&
            lastW == w && lastH == h && lastRadius == cornerRadius &&
            lastRefraction == refraction && lastBgColor == bgColor
        ) {
            return
        }

        lastStyle = blurStyle
        lastStrength = strength
        lastX = x
        lastY = y
        lastW = w
        lastH = h
        lastRadius = cornerRadius
        lastRefraction = refraction
        lastBgColor = bgColor

        val factor = scaleFactor.coerceAtLeast(1).toFloat()

        // The blur passes work in framebuffer pixels. The glass style samples further outside the
        // rectangle (edge refraction), so its blur region is padded to keep sharp, unblurred
        // pixels from bleeding into the glass.
        val pad = if (blurStyle == BlurStyle.LIQUID_GLASS) {
            (height * 0.05F + strength * 1.5F).coerceAtMost(height * 0.12F)
        } else {
            0F
        }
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

        val manager = group.listShaders.getOrNull(2)?.shaderManager ?: return

        manager.getShaderUniform("Rect").set(x * factor, (height - y - h) * factor, w * factor, h * factor)
        manager.getShaderUniform("Radius").set(cornerRadius * factor)
        manager.getShaderUniform("Alpha").set(1F)

        if (blurStyle == BlurStyle.LIQUID_GLASS) {
            // Same rule as the reference: a bevel of 22% of the short side, clamped to 4..18px.
            manager.getShaderUniform("Thickness").set((minOf(w, h) * 0.22F).coerceIn(4F, 18F) * factor)
            manager.getShaderUniform("Refract").set(1.5F)
            manager.getShaderUniform("Refraction").set(refraction.coerceIn(0F, 3F))
            manager.getShaderUniform("Dispersion").set(0.02F)
            manager.getShaderUniform("EdgeHighlight").set(0.08F)
            manager.getShaderUniform("Specular").set(0.35F)
            manager.getShaderUniform("Fresnel").set(0.5F)
        } else {
            // Plain blur: the composite still owns the SDF edge, but every optic is disabled.
            manager.getShaderUniform("Thickness").set(1F)
            manager.getShaderUniform("Refraction").set(0F)
            manager.getShaderUniform("Dispersion").set(0F)
            manager.getShaderUniform("EdgeHighlight").set(0F)
            manager.getShaderUniform("Specular").set(0F)
            manager.getShaderUniform("Fresnel").set(0F)
        }

        manager.getShaderUniform("BgColor").set(
            ((bgColor shr 16) and 0xFF) / 255F,
            ((bgColor shr 8) and 0xFF) / 255F,
            (bgColor and 0xFF) / 255F,
            (((bgColor ushr 24) and 0xFF) / 255F).coerceIn(0F, 1F)
        )
    }

    /**
     * True when the blur pipeline can actually be used, i.e. the caller may paint its panel
     * through the shader instead of drawing a separate (aliased) polygon on top.
     */
    fun canUseGlass(): Boolean {
        if (!OpenGlHelper.isFramebufferEnabled()) {
            return false
        }

        return obtainGroup() != null
    }

    fun sizeHasChanged(scaleFactor: Int, width: Int, height: Int): Boolean =
        !buffersCreated || lastFactor != scaleFactor || lastWidth != width || lastHeight != height

    /**
     * Restricts the passes to the given scaled rectangle plus the kernel footprint.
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
     * Blurs the given rectangle (square corners) and re-draws it.
     */
    fun draw(x: Float, y: Float, width: Float, height: Float, radius: Float) {
        blurAreaRounded(x, y, x + width, y + height, 0F, radius, style)
    }

    /* ------------------------------------------------------------------ *
     *  Region blur (Aerolite `me.stars.utils.BlurUtils` port)              *
     *  Used by the HUD elements and TabGUI to blur only the area they      *
     *  cover instead of the whole screen.                                  *
     * ------------------------------------------------------------------ */

    private fun blur(
        posX: Float, posY: Float, posXEnd: Float, posYEnd: Float, blurStrength: Float,
        blurStyle: BlurStyle, cornerRadius: Float, refraction: Float, bgColor: Int
    ) {
        if (!OpenGlHelper.isFramebufferEnabled()) {
            return
        }

        val x = minOf(posX, posXEnd)
        val y = minOf(posY, posYEnd)
        val x2 = maxOf(posX, posXEnd)
        val y2 = maxOf(posY, posYEnd)

        val w = x2 - x
        val h = y2 - y
        if (w <= 0F || h <= 0F) {
            return
        }

        // Sub-pixel slivers are not worth a full shader round trip.
        if (w * h < 4F) {
            return
        }

        val sc = scaled()

        // Fully off-screen widgets would only cost three passes for nothing.
        if (x2 < 0F || y2 < 0F || x > sc.scaledWidth || y > sc.scaledHeight) {
            return
        }

        // blurArea.fsh divides by Radius (1.0 / radius). With radius == 0 that is Infinity, the
        // SCurve weight becomes NaN and the whole region is written as NaN -> pure black.
        val radius = if (blurStrength <= 0F) 8F else blurStrength.coerceIn(1F, 30F)

        val scaleFactor = sc.scaleFactor
        val width = sc.scaledWidth
        val height = sc.scaledHeight

        val group = ensureFramebuffers(scaleFactor, width, height) ?: return
        val result = outputBuffer ?: return

        setValues(
            group, blurStyle, radius, x, y, w, h, width.toFloat(), height.toFloat(),
            scaleFactor, cornerRadius, refraction, bgColor
        )

        val scissor = beginScissor(x, y, w, h, sc, radius)

        try {
            group.mainFramebuffer.bindFramebuffer(true)
            group.loadShaderGroup(mc.timer.renderPartialTicks)
            mc.framebuffer.bindFramebuffer(true)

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
        }

        GlStateManager.enableAlpha()
    }

    /** Blurs a rectangular area (square corners). */
    @JvmOverloads
    fun blurArea(
        x: Float, y: Float, x2: Float, y2: Float, blurStrength: Float,
        blurStyle: BlurStyle = style, refraction: Float = 1F, bgColor: Int = 0
    ) = blur(x, y, x2, y2, blurStrength, blurStyle, 0F, refraction, bgColor)

    /** Blurs a rounded rectangular area. */
    @JvmOverloads
    fun blurAreaRounded(
        x: Float, y: Float, x2: Float, y2: Float, rad: Float, blurStrength: Float,
        blurStyle: BlurStyle = style, refraction: Float = 1F, bgColor: Int = 0
    ) = blur(x, y, x2, y2, blurStrength, blurStyle, rad, refraction, bgColor)
}
