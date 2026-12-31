package org.openmaic.mobile

import android.graphics.Bitmap
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val PACKAGE = "http://schemas.openxmlformats.org/package/2006"
private const val NS = """xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="$OFFICE""""
private const val GROUP = """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>"""

// PresentationML with one shared blank layout and full-slide PNGs. No external relationships.
internal suspend fun presentation(file: File, course: Course, render: suspend (JSONObject) -> Bitmap) {
    ZipOutputStream(file.outputStream().buffered()).use { zip ->
        fun xml(path: String, value: String) = zip.entry(path, value.toByteArray())
        fun rels(path: String, pairs: List<Pair<String, String>>) {
            val entries = pairs.mapIndexed { i, (type, target) ->
                """<Relationship Id="rId${i + 1}" Type="$OFFICE/$type" Target="$target"/>"""
            }.joinToString("")
            xml(path, """<Relationships xmlns="$PACKAGE/relationships">$entries</Relationships>""")
        }
        val count = 1..course.scenes.size
        val parts = listOf("presentation" to "presentation.main", "slideMasters/slideMaster1" to "slideMaster",
            "slideLayouts/slideLayout1" to "slideLayout") + count.map { "slides/slide$it" to "slide" }
        val overrides = parts.joinToString("") { (part, type) ->
            """<Override PartName="/ppt/$part.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.$type+xml"/>"""
        }
        xml("[Content_Types].xml", """<Types xmlns="$PACKAGE/content-types">
            <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
            <Default Extension="xml" ContentType="application/xml"/><Default Extension="png" ContentType="image/png"/>
            <Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>
            $overrides</Types>""")
        rels("_rels/.rels", listOf("officeDocument" to "ppt/presentation.xml"))
        rels("ppt/_rels/presentation.xml.rels", listOf("slideMaster" to "slideMasters/slideMaster1.xml") +
            count.map { "slide" to "slides/slide$it.xml" })
        val ids = count.joinToString("") { """<p:sldId id="${255 + it}" r:id="rId${it + 1}"/>""" }
        xml("ppt/presentation.xml", """<p:presentation $NS>
            <p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>
            <p:sldIdLst>$ids</p:sldIdLst><p:sldSz cx="12192000" cy="6858000"/>
            <p:notesSz cx="6858000" cy="9144000"/></p:presentation>""")
        val tree = "<p:cSld><p:spTree>$GROUP</p:spTree></p:cSld>"
        xml("ppt/slideMasters/slideMaster1.xml", """<p:sldMaster $NS>$tree
            <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2"
            accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
            <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst></p:sldMaster>""")
        rels("ppt/slideMasters/_rels/slideMaster1.xml.rels", listOf("slideLayout" to "../slideLayouts/slideLayout1.xml",
            "theme" to "../theme/theme1.xml"))
        xml("ppt/slideLayouts/slideLayout1.xml", """<p:sldLayout $NS type="blank" preserve="1">$tree</p:sldLayout>""")
        rels("ppt/slideLayouts/_rels/slideLayout1.xml.rels", listOf("slideMaster" to "../slideMasters/slideMaster1.xml"))
        val colors = listOf("dk1", "lt1", "dk2", "lt2", "accent1", "accent2", "accent3", "accent4",
            "accent5", "accent6", "hlink", "folHlink").zip(listOf("000000", "FFFFFF", "201945", "F5F3FF",
            "6947BD", "238576", "F4A544", "346ABC", "C05381", "695F80", "414BBB", "803A88"))
            .joinToString("") { (tag, hex) -> """<a:$tag><a:srgbClr val="$hex"/></a:$tag>""" }
        val font = """<a:latin typeface="Arial"/><a:ea typeface="Microsoft YaHei"/><a:cs typeface="Arial"/>"""
        val fill = """<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>"""
        xml("ppt/theme/theme1.xml", """<a:theme $NS name="OpenMAIC"><a:themeElements>
            <a:clrScheme name="OpenMAIC">$colors</a:clrScheme>
            <a:fontScheme name="OpenMAIC"><a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme>
            <a:fmtScheme name="OpenMAIC"><a:fillStyleLst>${fill.repeat(3)}</a:fillStyleLst>
            <a:lnStyleLst>${"<a:ln>$fill</a:ln>".repeat(3)}</a:lnStyleLst>
            <a:effectStyleLst>${"<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)}</a:effectStyleLst>
            <a:bgFillStyleLst>${fill.repeat(3)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>""")
        for (n in count) {
            val image = render(course.scenes[n - 1])
            try {
                zip.putNextEntry(ZipEntry("ppt/media/page$n.png"))
                check(image.compress(Bitmap.CompressFormat.PNG, 100, zip))
                zip.closeEntry()
            } finally {
                image.recycle()
            }
            rels("ppt/slides/_rels/slide$n.xml.rels", listOf("slideLayout" to "../slideLayouts/slideLayout1.xml",
                "image" to "../media/page$n.png"))
            xml("ppt/slides/slide$n.xml", """<p:sld $NS><p:cSld><p:spTree>$GROUP
                <p:pic><p:nvPicPr><p:cNvPr id="2" name="Page $n"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>
                <p:blipFill><a:blip r:embed="rId2"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>
                <p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="12192000" cy="6858000"/></a:xfrm>
                <a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic></p:spTree></p:cSld></p:sld>""")
        }
    }
}
