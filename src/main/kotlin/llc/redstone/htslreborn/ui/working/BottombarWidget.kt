package llc.redstone.htslreborn.ui.working

import llc.redstone.htslreborn.HTSLReborn.MC
import llc.redstone.htslreborn.queue.Progress
import llc.redstone.htslreborn.queue.Queue
import llc.redstone.htslreborn.ui.Icon
import llc.redstone.htslreborn.ui.IconWidget
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FontDescription
import net.minecraft.network.chat.Style
import net.minecraft.resources.Identifier

class BottombarWidget(
    x: Int, y: Int
) : IconWidget(x, y, 223, 17, Component.translatable("htslreborn.working.bottombar")) {
    companion object {
        val BACKGROUND_PLAY = Identifier.fromNamespaceAndPath("htslreborn", "textures/ui/bottombar/bottombar_play.png")
        val BACKGROUND_PAUSE = Identifier.fromNamespaceAndPath("htslreborn", "textures/ui/bottombar/bottombar_pause.png")
        val MCFIVE_FONT = FontDescription.Resource(Identifier.fromNamespaceAndPath("htslreborn", "mc_five"))
        val WORKING_COMPONENT = Component.translatable("htslreborn.working.label").withStyle(Style.EMPTY.withFont(MCFIVE_FONT))
    }

    override val BACKGROUND: Identifier
        get() = when (Queue.paused) {
            true -> BACKGROUND_PLAY
            false -> BACKGROUND_PAUSE
        }

    override val icons = listOf(
        Icon(208, 0, tooltip = Component.translatable("htslreborn.working.bottombar.clear")) {
            Queue.clear(true, discardContainers = true)
        },
        Icon(192, 0, disabled = Queue.paused, tooltip = Component.translatable("htslreborn.working.bottombar.pause")) {
            Queue.pause()
        },
        Icon(192, 0, disabled = !Queue.paused, tooltip = Component.translatable("htslreborn.working.bottombar.resume")) {
            Queue.resume()
        }
    )

    override fun extractWidgetRenderState(guiGraphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        super.extractWidgetRenderState(guiGraphics, mouseX, mouseY, delta)

        this.renderRelative(guiGraphics, mouseX, mouseY, delta)
    }

    fun renderRelative(guiGraphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, delta: Float) {
        val progressPixels = width * (Progress.fraction.coerceIn(0f, 1f))

        guiGraphics.text(
            MC.font,
            WORKING_COMPONENT,
            x + 6,
            y + 6,
            0xFF808080.toInt(),
            false
        )

        val component = Progress.getComponent()
            .setStyle(Style.EMPTY.withFont(MCFIVE_FONT))

        val textWidth = MC.font.width(component)

        guiGraphics.text(
            MC.font,
            component,
            x + 188 - textWidth,
            y + 6,
            0xFF808080.toInt(),
            false
        )

        guiGraphics.enableScissor(x, y, x + progressPixels.toInt(), y + 20)
        guiGraphics.blit(
            RenderPipelines.GUI_TEXTURED,
            BACKGROUND,
            x,
            y,
            0.0f,
            0.0f,
            width,
            height,
            width,
            height,
            0xFF69b72b.toInt()
        )
        guiGraphics.text(
            MC.font,
            WORKING_COMPONENT,
            x + 6,
            y + 6,
            0xFF355C16.toInt(),
            false
        )
        guiGraphics.text(
            MC.font,
            component,
            x + 188 - textWidth,
            y + 6,
            0xFF355C16.toInt(),
            false
        )
        guiGraphics.disableScissor()

        for (icon in icons) {
            if (!icon.isHovered(mouseX - x, mouseY - y)) continue
            if (icon.x > progressPixels.toInt()) continue
            guiGraphics.enableScissor(icon.x + x, y, x + progressPixels.toInt(), y + 20)
            guiGraphics.blit(
                RenderPipelines.GUI_TEXTURED,
                if (Queue.paused) BACKGROUND_PLAY else BACKGROUND_PAUSE,
                x,
                y,
                0.0f,
                0.0f,
                width,
                height,
                width,
                height,
                0xFF4E8922.toInt()
            )
            guiGraphics.disableScissor()
            break
        }
    }
}