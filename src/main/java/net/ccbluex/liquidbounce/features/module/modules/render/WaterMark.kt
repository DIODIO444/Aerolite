/*
 * Ported from Lyasim-Public b11.3 (net.ccbluex.liquidbounce.features.module.modules.render.WaterMark).
 *
 * The original uses Lyasim-only assets (logo_icon.png / watermark_images/user|ms|fps.png),
 * fontGoogleSans40 and GlowUtils. Those do not exist here, so the icons are replaced by coloured
 * text and the glow uses the client's drawShadow helper. Layout, settings and behaviour follow
 * the original implementation.
 */
package net.ccbluex.liquidbounce.features.module.modules.render

import net.ccbluex.liquidbounce.event.Render2DEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.Category
import net.ccbluex.liquidbounce.features.module.Module
import net.ccbluex.liquidbounce.ui.font.Fonts
import net.ccbluex.liquidbounce.utils.client.ServerUtils
import net.ccbluex.liquidbounce.utils.render.RenderUtils
import net.ccbluex.liquidbounce.utils.render.animation.AnimationUtil
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.ScaledResolution
import java.awt.Color
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max
import kotlin.math.pow

object WaterMark : Module("WaterMark", Category.RENDER) {

    private val clientName by text("Client-Name", "Aerolite")
    private val animationSpeed by float("Animation-Speed", 0.45F, 0.05F..1F)
    private val customIP by boolean("Custom-IP", false)
    private val ip by text("Server-IP", "aerolite.dev") { customIP }
    private val red by int("Text-Red", 255, 0..255)
    private val green by int("Text-Green", 255, 0..255)
    private val blue by int("Text-Blue", 255, 0..255)
    private val shadow by boolean("Shadow", false)
    private val shadowStrength by int("Shadow-Strength", 1, 1..2) { shadow }
    private val backgroundAlpha by int("Background-Alpha", 160, 0..255)
    private val buttonColor by color("Button-Color", Color(20, 150, 180, 255))
    private val moduleNotify by boolean("Notification", true)

    private const val NOTIFICATION_HEIGHT = 37F
    private const val PILL_HEIGHT = 28F

    private var startY = 0F
    private var animStartX = 0F
    private var animEndX = 100F
    private var animNotificationEndY = NOTIFICATION_HEIGHT

    private val notifications = CopyOnWriteArrayList<Notification>()

    private val font get() = Fonts.fontSemibold35
    private val smallFont get() = Fonts.fontRegular35

    /* ------------------------------------------------------------------ *
     *  Main watermark pill                                                *
     * ------------------------------------------------------------------ */

    private fun drawNormal3() {
        val name = clientName
        val username = mc.session?.username ?: "Unknown"
        val fps = Minecraft.getDebugFPS()
        val ping = if (mc.thePlayer != null && mc.netHandler != null) {
            mc.netHandler.getPlayerInfo(mc.thePlayer.uniqueID)?.responseTime ?: 0
        } else {
            0
        }
        val server = if (customIP) ip else (ServerUtils.remoteIp ?: "SinglePlayer")

        val accent = Color(red, green, blue, 255).rgb
        val white = Color.WHITE.rgb
        val pingColor = Color(0, 255, 0, 255).rgb

        val padding = 8F
        val iconSize = 13F
        val spacing = 6F
        val dotSpacing = 12F

        val nameWidth = font.getStringWidth(name).toFloat()
        val userWidth = font.getStringWidth(username).toFloat() - 1F
        val pingWidth = font.getStringWidth("$ping ms").toFloat()
        val toWidth = font.getStringWidth(" to ").toFloat()
        val serverWidth = font.getStringWidth(server).toFloat()
        val fpsWidth = font.getStringWidth("$fps fps").toFloat()

        val totalWidth = padding + iconSize + spacing + nameWidth + dotSpacing +
                iconSize + spacing + userWidth + dotSpacing +
                iconSize + spacing + pingWidth + toWidth + serverWidth + dotSpacing +
                iconSize + spacing + fpsWidth + padding + 10F

        val targetStartX = (scaledWidth - totalWidth) / 2F
        val targetEndX = targetStartX + totalWidth
        animStartX = AnimationUtil.base(animStartX.toDouble(), targetStartX.toDouble(), animationSpeed.toDouble())
            .toFloat().coerceAtLeast(0F)
        animEndX = AnimationUtil.base(animEndX.toDouble(), targetEndX.toDouble(), animationSpeed.toDouble())
            .toFloat().coerceAtLeast(0F)

        val bg = Color(0, 0, 0, backgroundAlpha.coerceIn(0, 255)).rgb
        RenderUtils.drawRoundedRect(animStartX, startY, animEndX, startY + PILL_HEIGHT, bg, PILL_HEIGHT / 2F)
        showShadow(animStartX, startY, totalWidth, PILL_HEIGHT)

        val textBaseY = startY + (PILL_HEIGHT - font.height) / 2F + font.height - 8F

        var x = animStartX + padding

        // The original draws a logo icon here; use a coloured glyph instead.
        font.drawString("◆", x, textBaseY, accent)
        x += iconSize + spacing
        font.drawString(name, x, textBaseY, accent)
        x += nameWidth + dotSpacing

        drawCenteredDot(x, textBaseY)
        x += 4F
        font.drawString("◉", x, textBaseY, white)
        x += iconSize + spacing
        font.drawString(username, x - 1F, textBaseY, white)
        x += userWidth + dotSpacing

        drawCenteredDot(x, textBaseY)
        x += 4F
        font.drawString("▸", x, textBaseY, pingColor)
        x += iconSize + spacing
        font.drawString("$ping ms", x, textBaseY, pingColor)
        x += pingWidth
        font.drawString(" to ", x, textBaseY, white)
        x += toWidth
        font.drawString(server, x, textBaseY, white)
        x += serverWidth + dotSpacing

        drawCenteredDot(x - 1F, textBaseY)
        x += 3F
        font.drawString("▰", x, textBaseY, white)
        x += iconSize + spacing
        font.drawString("$fps fps", x, textBaseY, white)
    }

    private fun drawCenteredDot(x: Float, textBaseY: Float) {
        val dotY = textBaseY - font.height / 2F + 3F
        font.drawString("·", x - 3F, dotY, Color(180, 180, 180, 255).rgb)
    }

    private fun showShadow(x: Float, y: Float, width: Float, height: Float) {
        if (!shadow) return
        // GlowUtils is Lyasim-only; the client's built-in drop shadow is close enough.
        RenderUtils.drawShadow(x, y, width + shadowStrength * 6F, height + shadowStrength * 6F)
    }

    /* ------------------------------------------------------------------ *
     *  Module toggle notifications                                        *
     * ------------------------------------------------------------------ */

    @JvmStatic
    @JvmOverloads
    fun showToggleNotification(
        title: String,
        message: String,
        enabled: Boolean,
        duration: Long = 3000L,
        moduleName: String? = null
    ) {
        if (!state || !moduleNotify) return
        notifications.removeAll { it is ToggleNotification && it.moduleName == moduleName }
        notifications.add(ToggleNotification(title, message, duration, enabled, moduleName ?: ""))
    }

    private fun updateNotifications() {
        notifications.forEach { it.update() }
        notifications.removeAll { it.isMarkedForDelete }
    }

    private fun calcNotification(): Pair<Float, Float> {
        if (notifications.isEmpty()) return 0F to 0F

        var totalHeight = 0F
        var maxWidth = 0F
        notifications.forEach {
            totalHeight += it.height
            maxWidth = max(maxWidth, font.getStringWidth(it.message) + 45F)
        }
        return maxWidth to totalHeight
    }

    private fun drawNotificationsUI(startY: Float) {
        val (width, height) = calcNotification()
        val startX = (scaledWidth - width) / 2F

        animNotificationEndY = AnimationUtil.base(
            animNotificationEndY.toDouble(), (startY + height).toDouble(), 0.6
        ).toFloat().coerceAtLeast(0F)
        animStartX = AnimationUtil.base(animStartX.toDouble(), startX.toDouble(), 0.8)
            .toFloat().coerceAtLeast(0F)
        animEndX = AnimationUtil.base(animEndX.toDouble(), (startX + width + 3F).toDouble(), 0.8)
            .toFloat().coerceAtLeast(0F)

        val bg = Color(0, 0, 0, backgroundAlpha.coerceIn(0, 255)).rgb
        RenderUtils.drawRoundedRect(animStartX, startY, animEndX, animNotificationEndY, bg, 10F)
        showShadow(animStartX, startY, animEndX - startX, animNotificationEndY - startY)

        var currentY = startY
        notifications.forEach {
            if (height > 0F) {
                it.draw(startX, currentY)
                currentY += it.height
            }
        }
    }

    private fun drawToggleButton(
        startX: Float, startY: Float, boardHeight: Float,
        moduleState: Boolean, animationState: SwitchAnimationState
    ) {
        val buttonHeight = 19F
        val buttonWidth = 30F
        val distance = 4F
        val rounded = buttonHeight / 2F
        val smallHeight = buttonHeight - distance * 2F
        val toBigBorder = 6F

        animationState.updateState(moduleState)
        val animation = animationState.output.toFloat()

        val buttonY = startY + (boardHeight - buttonHeight) / 2F
        val trackX = startX + toBigBorder
        val inactive = Color(108, 108, 108, 255).rgb
        val active = Color(
            buttonColor.red, buttonColor.green, buttonColor.blue, 255
        ).rgb
        val trackColor = if (moduleState) active else Color.DARK_GRAY.rgb

        RenderUtils.drawRoundedRect(
            trackX + 1F, buttonY + 1F, trackX + buttonWidth - 1F, buttonY + buttonHeight - 1F,
            trackColor, rounded - 1F
        )

        val knobX = trackX + distance +
                (buttonWidth - distance * 2F - smallHeight) * animation
        val knobColor = if (!moduleState) {
            Color.DARK_GRAY.rgb
        } else {
            Color(
                (buttonColor.red + 50).coerceAtMost(255),
                (buttonColor.green + 50).coerceAtMost(255),
                (buttonColor.blue + 50).coerceAtMost(255),
                255
            ).rgb
        }
        RenderUtils.drawRoundedRect(
            knobX, buttonY + distance, knobX + smallHeight, buttonY + distance + smallHeight,
            knobColor, smallHeight / 2F
        )
    }

    private fun drawToggleText(startX: Float, startY: Float, pair: Pair<String, String>, boardHeight: Float) {
        val textX = startX + 37F + 5F
        font.drawString(pair.first, textX, startY + boardHeight / 2F - 11F, Color.WHITE.rgb)
        smallFont.drawString(pair.second, textX, startY + boardHeight / 2F + 2F, Color.WHITE.rgb)
    }

    private val scaledWidth: Int get() = ScaledResolution(mc).scaledWidth

    private val onRender2D = handler<Render2DEvent> {
        if (!state) return@handler

        updateNotifications()
        val sc = ScaledResolution(mc)
        startY = sc.scaledHeight / 20F

        if (notifications.isNotEmpty() && moduleNotify) {
            drawNotificationsUI(startY)
        } else {
            drawNormal3()
        }
    }

    /* ------------------------------------------------------------------ *
     *  Helpers ported from the original                                   *
     * ------------------------------------------------------------------ */

    private enum class Direction { FORWARDS, BACKWARDS }

    private class EaseOutExpo(private val duration: Long, private val end: Double) {
        private var start = 0.0
        private var startTime = System.currentTimeMillis()
        private var direction = Direction.FORWARDS

        fun setDirection(newDirection: Direction) {
            if (direction != newDirection) {
                direction = newDirection
                startTime = System.currentTimeMillis()
                start = output
            }
        }

        val output: Double
            get() {
                val elapsed = (System.currentTimeMillis() - startTime).coerceAtMost(duration)
                val progress = elapsed.toDouble() / duration
                val result = when (direction) {
                    Direction.FORWARDS ->
                        if (progress == 1.0) end else (-2.0.pow(-10.0 * progress) + 1.0) * end
                    Direction.BACKWARDS ->
                        if (progress == 1.0) 0.0 else 2.0.pow(-10.0 * progress) * end
                }
                return result.coerceIn(0.0, end)
            }
    }

    private class SwitchAnimationState {
        private val animation = EaseOutExpo(300L, 1.0)

        fun updateState(moduleState: Boolean) =
            animation.setDirection(if (moduleState) Direction.FORWARDS else Direction.BACKWARDS)

        val output: Double get() = animation.output
    }

    private abstract class Notification(
        val id: String = UUID.randomUUID().toString(),
        var title: String,
        var message: String,
        var createTime: Long = System.currentTimeMillis(),
        val duration: Long = 3000L
    ) {
        var isMarkedForDelete = false
        open var enabled = false
        open val height: Float get() = NOTIFICATION_HEIGHT

        abstract fun draw(x: Float, y: Float)

        fun update() {
            if (isFading()) isMarkedForDelete = true
        }

        fun isFading(): Boolean =
            System.currentTimeMillis() > createTime + duration || isMarkedForDelete
    }

    private class ToggleNotification(
        title: String, message: String, duration: Long, enabled: Boolean, val moduleName: String
    ) : Notification(title = title, message = message, duration = duration) {
        private val animationState = SwitchAnimationState()

        init {
            this.enabled = enabled
        }

        override fun draw(x: Float, y: Float) {
            drawToggleButton(x, y, NOTIFICATION_HEIGHT, enabled, animationState)
            drawToggleText(x, y, title to message, NOTIFICATION_HEIGHT)
        }
    }
}
