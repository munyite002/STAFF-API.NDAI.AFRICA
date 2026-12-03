package com.ndai.staff.recruitment;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ndai.staff.files.FileService;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import java.io.ByteArrayInputStream;

/**
 * Text from a CV for the match score. Scanned PDFs with no text layer give NO_TEXT: the score then uses form answers
 * only and the application is flagged for manual review.
 */
// ponytail: no OCR and no .doc (old Word) support; candidates upload PDF or DOCX. Add OCR as a worker if scanned CVs are common.
final class CvText {

    record Extracted(String text, String status) {
    }

    private static final int MAX_CHARS = 100_000;
    private static final int MAX_PAGES = 30;

    private CvText() {
    }

    static Extracted extract(byte[] bytes, String mime) {
        try {
            String text;
            if (FileService.PDF.equals(mime)) {
                PdfReader reader = new PdfReader(bytes);
                try {
                    PdfTextExtractor ex = new PdfTextExtractor(reader);
                    StringBuilder sb = new StringBuilder();
                    for (int p = 1; p <= Math.min(reader.getNumberOfPages(), MAX_PAGES); p++) sb.append(ex.getTextFromPage(p)).append('\n');
                    text = sb.toString();
                } finally {
                    reader.close();
                }
            } else if (FileService.DOCX.equals(mime)) {
                try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes));
                     XWPFWordExtractor ex = new XWPFWordExtractor(doc)) {
                    text = ex.getText();
                }
            } else {
                return new Extracted(null, "NO_TEXT");
            }
            text = text == null ? "" : text.strip();
            if (text.length() < 20) return new Extracted(null, "NO_TEXT");
            return new Extracted(text.length() > MAX_CHARS ? text.substring(0, MAX_CHARS) : text, "OK");
        } catch (Exception | LinkageError e) {
            return new Extracted(null, "FAILED");
        }
    }
}
