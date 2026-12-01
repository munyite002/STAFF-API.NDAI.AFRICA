package com.ndai.staff.common;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;

import java.io.ByteArrayOutputStream;
import java.util.List;

/** Plain letters and review summaries. Generated once and stored as documents (DO-09). */
public final class Pdf {

    private Pdf() {
    }

    public static byte[] letter(String orgName, String title, List<String> paragraphs) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 56, 56, 56, 56);
        try {
            PdfWriter.getInstance(doc, out);
            doc.open();
            doc.add(new Paragraph(orgName, FontFactory.getFont(FontFactory.HELVETICA_BOLD, 10, Font.NORMAL)));
            Paragraph heading = new Paragraph(title, FontFactory.getFont(FontFactory.HELVETICA_BOLD, 16));
            heading.setSpacingBefore(18);
            heading.setSpacingAfter(12);
            doc.add(heading);
            Font body = FontFactory.getFont(FontFactory.HELVETICA, 11);
            for (String p : paragraphs) {
                Paragraph para = new Paragraph(p == null ? "" : p, body);
                para.setSpacingAfter(8);
                doc.add(para);
            }
            doc.close();
        } catch (DocumentException e) {
            throw new IllegalStateException("PDF generation failed", e);
        }
        return out.toByteArray();
    }
}
