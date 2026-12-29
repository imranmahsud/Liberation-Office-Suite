package com.liberation.office.core

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

object XmlDomUtils {
    fun newDocument(): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        return factory.newDocumentBuilder().newDocument()
    }

    fun parse(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isIgnoringComments = false
            try {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            } catch (_: Throwable) {
            }
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    fun serialize(doc: Document): ByteArray {
        val tf = TransformerFactory.newInstance()
        val transformer = tf.newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.STANDALONE, "yes")
            setOutputProperty(OutputKeys.INDENT, "no")
        }
        val writer = StringWriter()
        transformer.transform(DOMSource(doc), StreamResult(writer))
        return writer.toString().toByteArray(Charsets.UTF_8)
    }

    fun childElements(parent: Node): List<Element> {
        val list = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val item = children.item(i)
            if (item is Element) list.add(item)
        }
        return list
    }

    fun childElementsByLocalName(parent: Node, localName: String): List<Element> {
        val list = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val item = children.item(i)
            if (item is Element && (item.localName == localName || item.nodeName == localName || item.nodeName.endsWith(":$localName"))) {
                list.add(item)
            }
        }
        return list
    }

    fun firstChildByLocalName(parent: Node, localName: String): Element? =
        childElementsByLocalName(parent, localName).firstOrNull()

    fun findAllByLocalName(root: Element, localName: String): List<Element> {
        val result = mutableListOf<Element>()
        fun walk(el: Element) {
            if (el.localName == localName || el.nodeName == localName || el.nodeName.endsWith(":$localName")) {
                result.add(el)
            }
            val children = el.childNodes
            for (i in 0 until children.length) {
                val n = children.item(i)
                if (n is Element) walk(n)
            }
        }
        walk(root)
        return result
    }

    fun attr(el: Element, localName: String): String? {
        if (el.hasAttribute(localName)) return el.getAttribute(localName)
        val attrs = el.attributes
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            if (a.localName == localName || a.nodeName == localName || a.nodeName.endsWith(":$localName")) {
                return a.nodeValue
            }
        }
        return null
    }

    /**
     * Reads an OfficeDocument relationship attribute (e.g. `r:id`, `r:embed`, `r:link`, `r:dm`)
     * without colliding with an unprefixed `id="..."` attribute on the same element (such as `<p:sldId id="256" r:id="rId2"/>`).
     */
    fun relAttr(el: Element, localName: String = "id"): String? {
        val relNs = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        if (el.hasAttributeNS(relNs, localName)) {
            val v = el.getAttributeNS(relNs, localName)
            if (v.isNotEmpty()) return v
        }
        val attrs = el.attributes
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            val ns = a.namespaceURI
            val name = a.nodeName
            if ((ns != null && ns.contains("/relationships") && (a.localName == localName || name.endsWith(":$localName"))) ||
                name == "r:$localName" ||
                (name.endsWith(":$localName") && name != localName)
            ) {
                return a.nodeValue
            }
        }
        return if (localName != "id" && el.hasAttribute(localName)) el.getAttribute(localName) else null
    }

    fun escapeXml(text: String): String = buildString(text.length + 16) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }
}
