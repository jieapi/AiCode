package com.aicode.feature.settings.domain.parser

import com.aicode.feature.agent.domain.provider.model.ContainerElement
import com.aicode.feature.agent.domain.provider.model.FactSetElement
import com.aicode.feature.agent.domain.provider.model.ImageElement
import com.aicode.feature.agent.domain.provider.model.RowElement
import com.aicode.feature.agent.domain.provider.model.SpacerElement
import com.aicode.feature.agent.domain.provider.model.TextBlockElement
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveCardParserTest {

    private fun parse(json: String) = AdaptiveCardParser.parseAdaptiveCard(json)

    @Test
    fun root_readsGap() {
        val card = parse("""{"type":"AdaptiveCard","gap":10,"body":[]}""")
        assertEquals(10, card.gapDp)
        assertNull(parse("""{"type":"AdaptiveCard","body":[]}""").gapDp)
    }

    @Test
    fun container_borderAcceptsBoolOrColor() {
        val card = parse(
            """{"type":"AdaptiveCard","body":[
                {"type":"Container","border":false,"items":[]},
                {"type":"Container","border":"#FF0000","items":[]},
                {"type":"Container","items":[]}
            ]}"""
        )
        val plain = card.body[0] as ContainerElement
        val colored = card.body[1] as ContainerElement
        val untouched = card.body[2] as ContainerElement
        assertFalse(plain.border)
        assertTrue(colored.border)
        assertEquals("#FF0000", colored.borderColorHex)
        assertTrue(untouched.border)
        assertNull(untouched.borderColorHex)
    }

    @Test
    fun row_flexAndNumericWeightAreLayoutWeights() {
        val card = parse(
            """{"type":"AdaptiveCard","body":[
                {"type":"Row","items":[
                    {"type":"TextBlock","text":"a","flex":2},
                    {"type":"TextBlock","text":"b","weight":3},
                    {"type":"TextBlock","text":"c","weight":"Bolder"},
                    {"type":"Spacer","flex":1}
                ]}
            ]}"""
        )
        val row = card.body.single() as RowElement
        assertEquals(listOf(2f, 3f, null, 1f), row.itemWeights)
        val spacer = row.items[3] as SpacerElement
        assertEquals(1f, spacer.weight)
        assertEquals(TextBlockElement::class, row.items[2]::class)
    }

    @Test
    fun factSet_readsGapAndSize() {
        val card = parse("""{"type":"AdaptiveCard","body":[{"type":"FactSet","gap":2,"size":13,"facts":[{"title":"a","value":"1"}]}]}""")
        val facts = card.body.single() as FactSetElement
        assertEquals(2, facts.gapDp)
        assertEquals(13f, facts.fontSizeSp)
    }

    @Test
    fun image_readsPathAndViewBox() {
        val card = parse(
            """{"type":"AdaptiveCard","body":[
                {"type":"Image","path":"M0 0h1v1z","viewBox":"0 0 48 32","size":18},
                {"type":"Image","path":"M0 0h1v1z","viewBox":100},
                {"type":"Image","icon":"BarChart2"}
            ]}"""
        )
        val wide = card.body[0] as ImageElement
        val square = card.body[1] as ImageElement
        val named = card.body[2] as ImageElement
        assertEquals(48f, wide.viewBoxWidth)
        assertEquals(32f, wide.viewBoxHeight)
        assertEquals(18, wide.sizeDp)
        assertEquals(100f, square.viewBoxWidth)
        assertEquals(100f, square.viewBoxHeight)
        assertNull(named.path)
        assertEquals("BarChart2", named.icon)
    }

    @Test
    fun isVisible_hidesElementLikeVisible() {
        assertNull(AdaptiveCardParser.parseElement(Json.parseToJsonElement("""{"type":"TextBlock","text":"x","isVisible":false}""")))
        assertNull(AdaptiveCardParser.parseElement(Json.parseToJsonElement("""{"type":"TextBlock","text":"x","visible":false}""")))
        val shown = AdaptiveCardParser.parseElement(Json.parseToJsonElement("""{"type":"TextBlock","text":"x","isVisible":true}"""))
        assertEquals("x", (shown as TextBlockElement).text)
    }

    @Test
    fun textBlock_numericWeightIsNotFontWeight() {
        val element = AdaptiveCardParser.parseElement(Json.parseToJsonElement("""{"type":"TextBlock","text":"x","weight":2}""")) as TextBlockElement
        // 数值 weight 只在 Row 内当布局权重，字重按默认处理。
        assertEquals(com.aicode.feature.agent.domain.provider.model.TextWeight.DEFAULT, element.weight)
    }
}
