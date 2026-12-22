package com.example

import android.content.Context
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object FileBuilder {

  private const val MAX_OUTPUT_BYTES = 40L * 1024L * 1024L

  suspend fun buildAndSave(
    context: Context,
    params: JSONObject,
    onNeedsSaveFile: (filename: String, mimeType: String, tempFile: File) -> Unit
  ): JSONObject = withContext(Dispatchers.IO) {
    val rawName = params.optString("filename", "").trim().ifEmpty { "output.txt" }
    val format = params.optString("format", "").trim().lowercase()
      .ifEmpty { rawName.substringAfterLast('.', "txt").lowercase() }
    val cleanName = ensureExtension(NativeFileHandler.sanitizeFilename(rawName), format)
    val mimeType = NativeFileHandler.resolveMimeType(cleanName, null)

    val tempDir = File(context.cacheDir, "ai_build").apply { mkdirs() }
    val tempFile = File(tempDir, "build_${System.currentTimeMillis()}.tmp")

    try {
      when (format) {
        "zip" -> writeZip(tempFile, params.optJSONArray("files"), params.optString("content", ""), cleanName)
        "pdf" -> writePdf(tempFile, params.optString("title", ""), params.optString("content", ""))
        "docx" -> writeDocx(tempFile, params.optString("title", ""), params.optString("content", ""))
        "xlsx" -> writeXlsx(tempFile, params.optString("sheet_name", "Sheet1"), params.optJSONArray("rows"), params.optString("content", ""))
        else -> {
          val text = params.optString("content", "")
          val bytes = if (format == "csv") ("\uFEFF" + text).toByteArray(StandardCharsets.UTF_8) else text.toByteArray(StandardCharsets.UTF_8)
          if (bytes.size.toLong() > MAX_OUTPUT_BYTES) {
            throw IllegalStateException("Файл больше 40 МБ")
          }
          tempFile.writeBytes(bytes)
        }
      }

      val sizeBytes = tempFile.length()
      if (sizeBytes > MAX_OUTPUT_BYTES) {
        tempFile.delete()
        return@withContext JSONObject()
          .put("ok", false)
          .put("message", "Файл больше 40 МБ")
      }

      val (saveRes, savedName) = NativeFileHandler.trySaveFileToDownloads(context, cleanName, mimeType, tempFile)
      if (saveRes.ok) {
        tempFile.delete()
        withContext(Dispatchers.Main) {
          Toast.makeText(context, saveRes.message, Toast.LENGTH_SHORT).show()
        }
        return@withContext JSONObject()
          .put("ok", true)
          .put("filename", cleanName)
          .put("saved_as", savedName)
          .put("format", format)
          .put("size_bytes", sizeBytes)
          .put("mime_type", mimeType)
          .put("message", saveRes.message)
      } else if (saveRes.needsPicker) {
        withContext(Dispatchers.Main) {
          onNeedsSaveFile(cleanName, mimeType, tempFile)
        }
        return@withContext JSONObject()
          .put("ok", true)
          .put("pending_picker", true)
          .put("filename", cleanName)
          .put("format", format)
          .put("size_bytes", sizeBytes)
          .put("mime_type", mimeType)
          .put("message", "Выберите место для сохранения: $cleanName")
      } else {
        tempFile.delete()
        return@withContext JSONObject()
          .put("ok", false)
          .put("message", saveRes.message.ifBlank { context.getString(R.string.download_error) })
      }
    } catch (e: Exception) {
      tempFile.delete()
      return@withContext JSONObject()
        .put("ok", false)
        .put("message", e.message ?: context.getString(R.string.download_error))
    }
  }

  private fun ensureExtension(name: String, format: String): String {
    if (format.isBlank()) return name
    val currentExt = name.substringAfterLast('.', "").lowercase()
    return if (currentExt == format) name else "$name.$format"
  }

  private fun writeZip(outFile: File, filesArr: JSONArray?, fallbackContent: String, zipName: String) {
    val usedNames = mutableSetOf<String>()
    ZipOutputStream(FileOutputStream(outFile)).use { zos ->
      if (filesArr != null && filesArr.length() > 0) {
        for (i in 0 until filesArr.length()) {
          val obj = filesArr.optJSONObject(i) ?: continue
          val rawPath = obj.optString("name", "file_${i + 1}.txt").replace('\\', '/').trim('/')
          val parts = rawPath.split('/').filter { it.isNotBlank() && it != "." && it != ".." }
          var entryName = parts.joinToString("/").ifBlank { "file_${i + 1}.txt" }
          var k = 2
          val baseName = entryName
          while (!usedNames.add(entryName)) {
            entryName = "${k}_$baseName"
            k++
          }
          val entryContent = obj.optString("content", "")
          zos.putNextEntry(ZipEntry(entryName))
          zos.write(entryContent.toByteArray(StandardCharsets.UTF_8))
          zos.closeEntry()
        }
      } else {
        val inner = zipName.removeSuffix(".zip").ifBlank { "content" } + ".txt"
        zos.putNextEntry(ZipEntry(inner))
        zos.write(fallbackContent.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
      }
    }
  }

  private fun writePdf(outFile: File, title: String, content: String) {
    val pageWidth = 595
    val pageHeight = 842
    val margin = 44
    val maxWidth = pageWidth - margin * 2
    val usableHeight = pageHeight - margin * 2

    val bodyPaint = TextPaint().apply {
      isAntiAlias = true
      color = Color.BLACK
      textSize = 11f
    }
    val titlePaint = TextPaint().apply {
      isAntiAlias = true
      color = Color.BLACK
      textSize = 16f
      isFakeBoldText = true
    }

    val fullText = content.replace("\r\n", "\n").replace("\r", "\n")
    val paragraphs = fullText.split('\n')

    val doc = PdfDocument()
    var pageNumber = 1
    var page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
    var canvas = page.canvas
    var cursorY = margin.toFloat()

    fun newPage() {
      doc.finishPage(page)
      pageNumber++
      page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
      canvas = page.canvas
      cursorY = margin.toFloat()
    }

    if (title.isNotBlank()) {
      val layout = StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, maxWidth)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(2f, 1.15f)
        .build()
      canvas.save()
      canvas.translate(margin.toFloat(), cursorY)
      layout.draw(canvas)
      canvas.restore()
      cursorY += layout.height + 14f
    }

    for (line in paragraphs) {
      val safeLine = if (line.isEmpty()) " " else line
      val layout = StaticLayout.Builder.obtain(safeLine, 0, safeLine.length, bodyPaint, maxWidth)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(1.5f, 1.18f)
        .build()
      if (cursorY + layout.height > margin + usableHeight && cursorY > margin.toFloat()) {
        newPage()
      }
      var i = 0
      while (i < layout.lineCount) {
        val lineTop = layout.getLineTop(i)
        val lineBottom = layout.getLineBottom(i)
        val lineH = (lineBottom - lineTop).toFloat()
        if (cursorY + lineH > margin + usableHeight && cursorY > margin.toFloat()) {
          newPage()
        }
        val start = layout.getLineStart(i)
        val end = layout.getLineEnd(i)
        val sub = safeLine.substring(start, end).trimEnd('\n')
        canvas.drawText(sub, margin.toFloat(), cursorY + bodyPaint.textSize, bodyPaint)
        cursorY += lineH
        i++
      }
    }

    doc.finishPage(page)
    try {
      FileOutputStream(outFile).use { doc.writeTo(it) }
    } finally {
      doc.close()
    }
  }

  private fun escXml(s: String): String {
    return buildString(s.length) {
      for (ch in s) {
        when (ch) {
          '&' -> append("&amp;")
          '<' -> append("&lt;")
          '>' -> append("&gt;")
          '"' -> append("&quot;")
          '\'' -> append("&apos;")
          else -> if (ch.code >= 0x20 || ch == '\t' || ch == '\n') append(ch)
        }
      }
    }
  }

  private fun writeDocx(outFile: File, title: String, content: String) {
    val bodyXml = StringBuilder()
    if (title.isNotBlank()) {
      bodyXml.append("<w:p><w:r><w:rPr><w:b/><w:sz w:val=\"32\"/></w:rPr><w:t xml:space=\"preserve\">")
        .append(escXml(title))
        .append("</w:t></w:r></w:p>")
    }
    val lines = content.replace("\r\n", "\n").replace("\r", "\n").split('\n')
    for (raw in lines) {
      val trimmed = raw.trimEnd()
      val isHeading = trimmed.startsWith("#")
      val text = if (isHeading) trimmed.trimStart('#').trim() else trimmed
      bodyXml.append("<w:p>")
      if (text.isNotEmpty()) {
        bodyXml.append("<w:r>")
        if (isHeading) bodyXml.append("<w:rPr><w:b/><w:sz w:val=\"26\"/></w:rPr>")
        bodyXml.append("<w:t xml:space=\"preserve\">").append(escXml(text)).append("</w:t></w:r>")
      }
      bodyXml.append("</w:p>")
    }
    bodyXml.append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\"/></w:sectPr>")

    val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""

    val rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

    val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>$bodyXml</w:body>
</w:document>"""

    ZipOutputStream(FileOutputStream(outFile)).use { zos ->
      fun put(path: String, xml: String) {
        zos.putNextEntry(ZipEntry(path))
        zos.write(xml.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
      }
      put("[Content_Types].xml", contentTypes)
      put("_rels/.rels", rels)
      put("word/document.xml", document)
    }
  }

  private fun colName(index: Int): String {
    var n = index
    val sb = StringBuilder()
    while (n >= 0) {
      sb.append(('A' + (n % 26)))
      n = n / 26 - 1
    }
    return sb.reverse().toString()
  }

  private fun writeXlsx(outFile: File, sheetNameRaw: String, rowsArr: JSONArray?, csvFallback: String) {
    val sheetName = escXml(sheetNameRaw.ifBlank { "Sheet1" }.take(31))
    val rowsList = mutableListOf<List<String>>()
    if (rowsArr != null && rowsArr.length() > 0) {
      for (i in 0 until rowsArr.length()) {
        val row = rowsArr.optJSONArray(i) ?: continue
        val cells = mutableListOf<String>()
        for (j in 0 until row.length()) {
          cells.add(if (row.isNull(j)) "" else row.optString(j, ""))
        }
        rowsList.add(cells)
      }
    } else if (csvFallback.isNotBlank()) {
      csvFallback.replace("\r\n", "\n").split('\n').forEach { line ->
        if (line.isNotBlank()) {
          val sep = if (line.contains('\t')) '\t' else if (line.contains(';')) ';' else ','
          rowsList.add(line.split(sep).map { it.trim().trim('"') })
        }
      }
    }

    val sheetData = StringBuilder()
    rowsList.forEachIndexed { rIdx, row ->
      val rNum = rIdx + 1
      sheetData.append("<row r=\"$rNum\">")
      row.forEachIndexed { cIdx, cellVal ->
        val ref = "${colName(cIdx)}$rNum"
        val asNum = cellVal.trim().toDoubleOrNull()
        if (asNum != null && cellVal.trim().matches(Regex("^-?\\d+(\\.\\d+)?$"))) {
          sheetData.append("<c r=\"$ref\"><v>${cellVal.trim()}</v></c>")
        } else {
          sheetData.append("<c r=\"$ref\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${escXml(cellVal)}</t></is></c>")
        }
      }
      sheetData.append("</row>")
    }

    val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>"""

    val rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

    val wbRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
</Relationships>"""

    val workbook = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets><sheet name="$sheetName" sheetId="1" r:id="rId1"/></sheets>
</workbook>"""

    val sheet1 = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <sheetData>$sheetData</sheetData>
</worksheet>"""

    ZipOutputStream(FileOutputStream(outFile)).use { zos ->
      fun put(path: String, xml: String) {
        zos.putNextEntry(ZipEntry(path))
        zos.write(xml.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
      }
      put("[Content_Types].xml", contentTypes)
      put("_rels/.rels", rels)
      put("xl/workbook.xml", workbook)
      put("xl/_rels/workbook.xml.rels", wbRels)
      put("xl/worksheets/sheet1.xml", sheet1)
    }
  }
}
