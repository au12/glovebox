package com.au12.glovebox.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.au12.glovebox.data.Markdown
import com.au12.glovebox.data.MdBlock
import com.au12.glovebox.data.MdInline

/**
 * Notes as rich text. Whatever a note holds is drawn as headings, lists, checkboxes, tables and so on,
 * never as its raw markdown; `onLink` gets a tapped address (a web link, or a path on the Glovebox server).
 */
@Composable
fun MarkdownText(source: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge, onLink: (String) -> Unit = {}) {
    val blocks = remember(source) { Markdown.parse(source) }
    MarkdownBlocks(blocks, modifier, style, onLink)
}

@Composable
fun MarkdownBlocks(blocks: List<MdBlock>, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge, onLink: (String) -> Unit = {}) {
    val c = gb
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        var k = 0
        while (k < blocks.size) {
            when (val b = blocks[k]) {
                is MdBlock.Heading -> Text(
                    inline(b.text, onLink),
                    style = when (b.level) {
                        1 -> MaterialTheme.typography.headlineMedium
                        2 -> MaterialTheme.typography.titleLarge
                        3 -> MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp)
                        else -> MaterialTheme.typography.titleMedium
                    },
                    modifier = Modifier.padding(top = if (k == 0) 0.dp else 6.dp),
                )
                is MdBlock.Paragraph -> Text(inline(b.text, onLink), style = style)
                is MdBlock.Item -> {
                    // the run of list lines sits closer together than paragraphs do
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        while (k < blocks.size && blocks[k] is MdBlock.Item) {
                            ListLine(blocks[k] as MdBlock.Item, style, onLink)
                            k++
                        }
                    }
                    continue
                }
                is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(c.lineStrong, RoundedCornerShape(2.dp)))
                    Spacer(Modifier.width(12.dp))
                    MarkdownBlocks(b.blocks, Modifier.weight(1f), style.copy(color = c.text2), onLink)
                }
                is MdBlock.Code -> Box(
                    Modifier.fillMaxWidth().background(c.sunken, RoundedCornerShape(12.dp)).border(1.dp, c.line, RoundedCornerShape(12.dp))
                        .horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(b.text, style = style.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 20.sp), softWrap = false)
                }
                MdBlock.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(c.line))
                is MdBlock.Table -> TableBlock(b, style, onLink)
            }
            k++
        }
    }
}

@Composable
private fun ListLine(item: MdBlock.Item, style: TextStyle, onLink: (String) -> Unit) {
    val c = gb
    Row(Modifier.padding(start = (item.indent * 18).dp), verticalAlignment = Alignment.Top) {
        when {
            item.checked != null -> Icon(
                if (item.checked) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank, if (item.checked) "Done" else "Not done",
                tint = if (item.checked) c.text else c.text3, modifier = Modifier.padding(top = 2.dp).size(20.dp),
            )
            item.ordered -> Text("${item.number}.", style = style.copy(fontFeatureSettings = "tnum"), color = c.text2, modifier = Modifier.width(26.dp))
            else -> Text("•", style = style, color = c.text2, modifier = Modifier.width(18.dp))
        }
        if (item.checked != null) Spacer(Modifier.width(8.dp))
        Text(inline(item.text, onLink), style = if (item.checked == true) style.copy(color = c.text2) else style, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TableBlock(table: MdBlock.Table, style: TextStyle, onLink: (String) -> Unit) {
    val c = gb
    val cell = style.copy(fontSize = 15.sp, lineHeight = 20.sp)
    Box(Modifier.horizontalScroll(rememberScrollState())) {
        Column(Modifier.border(1.dp, c.line, RoundedCornerShape(8.dp))) {
            Row(Modifier.background(c.sunken).height(IntrinsicSize.Min)) {
                table.header.forEach { h -> Text(inline(h, onLink), style = cell.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.width(132.dp).padding(horizontal = 10.dp, vertical = 7.dp)) }
            }
            table.rows.forEach { row ->
                Box(Modifier.width((132 * table.header.size).dp).height(1.dp).background(c.line))
                Row(Modifier.height(IntrinsicSize.Min)) {
                    row.forEach { t -> Text(inline(t, onLink), style = cell, modifier = Modifier.width(132.dp).padding(horizontal = 10.dp, vertical = 7.dp)) }
                }
            }
        }
    }
}

@Composable
private fun inline(nodes: List<MdInline>, onLink: (String) -> Unit): AnnotatedString {
    val c = gb
    val link = TextLinkStyles(SpanStyle(color = c.text, textDecoration = TextDecoration.Underline))
    val code = SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, background = c.sunken)
    val open by androidx.compose.runtime.rememberUpdatedState(onLink)
    return remember(nodes, c.dark) {
        buildAnnotatedString {
            fun walk(list: List<MdInline>) {
                for (n in list) when (n) {
                    is MdInline.Text -> append(n.text)
                    is MdInline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { walk(n.children) }
                    is MdInline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { walk(n.children) }
                    is MdInline.Strike -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { walk(n.children) }
                    is MdInline.Code -> withStyle(code) { append("\u00A0" + n.text + "\u00A0") }
                    is MdInline.Link -> withLink(LinkAnnotation.Clickable(n.url, link) { open(n.url) }) { walk(n.children) }
                    is MdInline.Image -> withLink(LinkAnnotation.Clickable(n.url, link) { open(n.url) }) { append(n.alt.ifBlank { "Picture" }) }
                    MdInline.Break -> append('\n')
                }
            }
            walk(nodes)
        }
    }
}
