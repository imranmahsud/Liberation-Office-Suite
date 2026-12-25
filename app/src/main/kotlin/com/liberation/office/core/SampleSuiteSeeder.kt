package com.liberation.office.core

import android.content.Context
import android.net.Uri
import com.liberation.office.presenter.*
import com.liberation.office.tabulator.*
import com.liberation.office.worder.*
import java.io.File

object SampleSuiteSeeder {
    private const val PREF = "liberation_seed_prefs"
    private const val KEY_SEEDED = "samples_seeded_v1"

    fun ensureSeeded(context: Context) {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SEEDED, false)) return

        try {
            val docsDir = DocumentIoManager.getDocumentsDir(context)

            // 1. Tabulator .xlsx (A4 Portrait)
            val budgetWb = buildSampleWorkbook("Executive_Budget_A4.xlsx")
            val xlsxFile = File(docsDir, "Executive_Budget_A4.xlsx")
            xlsxFile.writeBytes(XlsxCodec.write(budgetWb))
            RecentFilesRepository.record(
                context,
                RecentDocumentEntry(
                    uriString = Uri.fromFile(xlsxFile).toString(),
                    displayName = xlsxFile.name,
                    type = SuiteDocumentType.TABULATOR,
                    extension = "xlsx",
                    pageSummary = "A4 PORTRAIT",
                    lastOpenedEpochMs = System.currentTimeMillis() - 5000
                )
            )

            // 2. Tabulator .xls (A4 Portrait BIFF8)
            val xlsFile = File(docsDir, "Field_Estimate_A4.xls")
            xlsFile.writeBytes(XlsBinaryCodec.write(budgetWb.copy(title = "Field_Estimate_A4.xls")))
            RecentFilesRepository.record(
                context,
                RecentDocumentEntry(
                    uriString = Uri.fromFile(xlsFile).toString(),
                    displayName = xlsFile.name,
                    type = SuiteDocumentType.TABULATOR,
                    extension = "xls",
                    pageSummary = "A4 PORTRAIT",
                    lastOpenedEpochMs = System.currentTimeMillis() - 4000
                )
            )

            // 3. Worder .docx (A4 Portrait)
            val wordDoc = buildSampleDocument("Engineering_Specification_A4.docx")
            val docxFile = File(docsDir, "Engineering_Specification_A4.docx")
            docxFile.writeBytes(DocxCodec.write(wordDoc))
            RecentFilesRepository.record(
                context,
                RecentDocumentEntry(
                    uriString = Uri.fromFile(docxFile).toString(),
                    displayName = docxFile.name,
                    type = SuiteDocumentType.WORDER,
                    extension = "docx",
                    pageSummary = "A4 PORTRAIT",
                    lastOpenedEpochMs = System.currentTimeMillis() - 3000
                )
            )

            // 4. Worder .doc (A4 Portrait)
            val docFile = File(docsDir, "Project_Brief_A4.doc")
            docFile.writeBytes(DocBinaryCodec.writeRtfDoc(wordDoc.copy(title = "Project_Brief_A4.doc")))
            RecentFilesRepository.record(
                context,
                RecentDocumentEntry(
                    uriString = Uri.fromFile(docFile).toString(),
                    displayName = docFile.name,
                    type = SuiteDocumentType.WORDER,
                    extension = "doc",
                    pageSummary = "A4 PORTRAIT",
                    lastOpenedEpochMs = System.currentTimeMillis() - 2000
                )
            )

            // 5. Presenter .pptx (A4 Landscape)
            val deck = buildSampleDeck("Architecture_Deck_A4_Landscape.pptx")
            val pptxFile = File(docsDir, "Architecture_Deck_A4_Landscape.pptx")
            pptxFile.writeBytes(PptxCodec.write(deck))
            RecentFilesRepository.record(
                context,
                RecentDocumentEntry(
                    uriString = Uri.fromFile(pptxFile).toString(),
                    displayName = pptxFile.name,
                    type = SuiteDocumentType.PRESENTER,
                    extension = "pptx",
                    pageSummary = "A4 LANDSCAPE",
                    lastOpenedEpochMs = System.currentTimeMillis() - 1000
                )
            )

            prefs.edit().putBoolean(KEY_SEEDED, true).apply()
        } catch (_: Throwable) {
        }
    }

    private fun buildSampleWorkbook(title: String): WorkbookModel {
        val wb = WorkbookModel.createBlankA4Portrait(title)
        val sheet = wb.activeSheet
        val hdrStyle = CellStyleSpec(
            bold = true,
            textColorArgb = 0xFFFFFFFF.toInt(),
            fillColorArgb = 0xFF14532D.toInt(),
            hAlign = CellHAlign.CENTER,
            borders = CellBordersSpec(BorderWeight.THIN, BorderWeight.THIN, BorderWeight.THIN, BorderWeight.THIN)
        )
        val moneyStyle = CellStyleSpec(
            numberFormat = "$#,##0.00",
            hAlign = CellHAlign.RIGHT,
            borders = CellBordersSpec(BorderWeight.THIN, BorderWeight.THIN, BorderWeight.THIN, BorderWeight.THIN)
        )
        sheet.columnWidthsPt[0] = 160.0
        sheet.columnWidthsPt[1] = 80.0
        sheet.columnWidthsPt[2] = 95.0
        sheet.columnWidthsPt[3] = 105.0

        sheet.cells[CellCoord(0, 0)] = CellData("Cost Item", evaluated = CellValue.TextVal("Cost Item"), style = hdrStyle)
        sheet.cells[CellCoord(0, 1)] = CellData("Qty", evaluated = CellValue.TextVal("Qty"), style = hdrStyle)
        sheet.cells[CellCoord(0, 2)] = CellData("Unit Rate", evaluated = CellValue.TextVal("Unit Rate"), style = hdrStyle)
        sheet.cells[CellCoord(0, 3)] = CellData("Total", evaluated = CellValue.TextVal("Total"), style = hdrStyle)

        val rows = listOf(
            Triple("Concrete Foundation", 45.0, 185.0),
            Triple("Reinforcing Steel", 12.0, 920.0),
            Triple("Earthwork Excavation", 140.0, 28.5),
            Triple("Formwork & Shoring", 85.0, 42.0)
        )
        rows.forEachIndexed { i, (item, qty, rate) ->
            val r = i + 1
            sheet.cells[CellCoord(r, 0)] = CellData(item, evaluated = CellValue.TextVal(item))
            sheet.cells[CellCoord(r, 1)] = CellData(qty.toString(), evaluated = CellValue.NumberVal(qty))
            sheet.cells[CellCoord(r, 2)] = CellData(rate.toString(), evaluated = CellValue.NumberVal(rate), style = moneyStyle)
            sheet.cells[CellCoord(r, 3)] = CellData("=B${r + 1}*C${r + 1}", formula = "B${r + 1}*C${r + 1}", style = moneyStyle)
        }
        sheet.cells[CellCoord(5, 0)] = CellData("Grand Total", evaluated = CellValue.TextVal("Grand Total"), style = hdrStyle)
        sheet.cells[CellCoord(5, 3)] = CellData("=SUM(D2:D5)", formula = "SUM(D2:D5)", style = moneyStyle.copy(bold = true))
        sheet.charts.add(
            SheetChart(
                title = "Cost Breakdown",
                kind = ChartKind.COLUMN,
                labelRange = MergedRange(1, 0, 4, 0),
                valueRange = MergedRange(1, 3, 4, 3),
                anchorRow = 7,
                anchorCol = 0
            )
        )
        FormulaEngine.recalculateWorkbook(wb)
        return wb
    }

    private fun buildSampleDocument(title: String): WordDocumentModel {
        val doc = WordDocumentModel.createBlankA4Portrait(title)
        doc.blocks.clear()
        doc.blocks.add(
            BlockElement.ParagraphBlock(
                styleId = ParagraphStyleId.TITLE,
                alignment = TextAlignMode.CENTER,
                runs = listOf(TextRunSpec("Engineering Specification", fontSizePt = 24f, bold = true, colorArgb = 0xFF1E3A8A.toInt()))
            )
        )
        doc.blocks.add(
            BlockElement.ParagraphBlock(
                alignment = TextAlignMode.JUSTIFY,
                runs = listOf(
                    TextRunSpec(
                        "This document is formatted strictly for A4 Portrait (210 × 297 mm) with 1-inch margins. " +
                            "Whether opened in Worder on Samsung Galaxy S25 Ultra or Microsoft Word on Windows, " +
                            "line wrapping, justification, and pagination remain invariant."
                    )
                )
            )
        )
        doc.blocks.add(
            BlockElement.TableBlock(
                colWidthsPt = listOf(150.0, 150.0, 150.0),
                rows = listOf(
                    BlockElement.TableRowSpec(
                        isHeader = true,
                        cells = listOf(
                            BlockElement.TableCellSpec(listOf(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Parameter", bold = true))))),
                            BlockElement.TableCellSpec(listOf(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Target", bold = true))))),
                            BlockElement.TableCellSpec(listOf(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Status", bold = true)))))
                        )
                    ),
                    BlockElement.TableRowSpec(
                        cells = listOf(
                            BlockElement.TableCellSpec(listOf(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Paper Size"))))),
                            BlockElement.TableCellSpec(listOf(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("A4 Portrait"))))),
                            BlockElement.TableCellSpec(listOf(BlockElement.ParagraphBlock(runs = listOf(TextRunSpec("Verified")))))
                        )
                    )
                )
            )
        )
        return doc
    }

    private fun buildSampleDeck(title: String): PresentationDeck {
        val deck = PresentationDeck.createBlankA4Landscape(title)
        deck.slides[0] = SlideModel(
            background = SlideBackgroundSpec.LinearGradient(0xFF0F172A.toInt(), 0xFF1E3A8A.toInt()),
            elements = mutableListOf(
                SlideElement.ShapeElement(
                    xPt = 72.0, yPt = 160.0, widthPt = 697.0, heightPt = 84.0,
                    shapeKind = ShapeKind.TEXT_BOX, isTextBox = true,
                    paragraphs = listOf(
                        SlideTextParagraph(
                            listOf(TextRunSpec("Liberation Office Presenter", fontSizePt = 36f, bold = true, colorArgb = 0xFFFFFFFF.toInt())),
                            alignment = TextAlignMode.CENTER
                        )
                    )
                ),
                SlideElement.ShapeElement(
                    xPt = 140.0, yPt = 260.0, widthPt = 560.0, heightPt = 60.0,
                    shapeKind = ShapeKind.ROUNDED_RECT,
                    fillColorArgb = 0xFFF97316.toInt(),
                    paragraphs = listOf(
                        SlideTextParagraph(
                            listOf(TextRunSpec("A4 Landscape • 297 × 210 mm • Fixed Coordinate Canvas", fontSizePt = 18f, bold = true, colorArgb = 0xFFFFFFFF.toInt())),
                            alignment = TextAlignMode.CENTER
                        )
                    )
                )
            ),
            speakerNotes = "Welcome to Liberation Presenter running in A4 Landscape."
        )
        return deck
    }
}
