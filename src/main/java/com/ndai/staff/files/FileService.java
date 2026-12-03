package com.ndai.staff.files;

import com.ndai.staff.common.ApiException;
import com.ndai.staff.common.TenantEntity;
import com.ndai.staff.security.CurrentUser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Stores uploads on local disk under STORAGE_DIR/orgId/randomKey. Type comes from the content, never the name (DO-01).
 */
// ponytail: local disk. For S3/R2, swap write/read here; nothing else touches storage.
@Service
public class FileService {

    public static final long MAX_BYTES = 10L * 1024 * 1024;
    public static final String PDF = "application/pdf";
    public static final String JPEG = "image/jpeg";
    public static final String PNG = "image/png";
    public static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    public static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    public static final Set<String> DOCUMENT_TYPES = Set.of(PDF, JPEG, PNG, DOCX, XLSX);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final StoredFile.Repo files;
    private final Path root;

    FileService(StoredFile.Repo files, @Value("${app.storage-dir}") String root) {
        this.files = files;
        this.root = Path.of(root).toAbsolutePath();
    }

    /** Sniffs, sanitises the name, strips image metadata, and stores. Refuses anything not in {@code allowed}. */
    public StoredFile store(byte[] bytes, String originalName, Set<String> allowed) {
        if (bytes.length == 0) throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_FILE", "The file is empty");
        if (bytes.length > MAX_BYTES) throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "Files can be at most 10 MB");
        String mime = sniff(bytes);
        if (mime == null || !allowed.contains(mime)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_FILE_TYPE", "Upload a PDF, JPG, PNG, DOCX or XLSX file");
        }
        if (mime.equals(JPEG) || mime.equals(PNG)) bytes = reencode(bytes, mime, 0); // DO-11: drops EXIF
        return save(bytes, originalName, mime);
    }

    /** Profile photo: any JPG/PNG, resized to at most 512 px and re-encoded (DO-11). */
    public StoredFile storePhoto(byte[] bytes, String originalName) {
        String mime = sniff(bytes);
        if (!JPEG.equals(mime) && !PNG.equals(mime)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_FILE_TYPE", "Upload a JPG or PNG photo");
        }
        if (bytes.length > MAX_BYTES) throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "Files can be at most 10 MB");
        return save(reencode(bytes, mime, 512), originalName, mime);
    }

    /** For files the server makes itself (letters, review PDFs). */
    public StoredFile storeGenerated(byte[] bytes, String filename, String mime) {
        return save(bytes, filename, mime);
    }

    public StoredFile require(UUID id) {
        return TenantEntity.owned(files.findById(id), "File");
    }

    /** Removes the record and its bytes (retention and data-deletion requests). */
    public void delete(StoredFile f) {
        try {
            Files.deleteIfExists(root.resolve(f.getOrgId().toString()).resolve(f.storageKey));
        } catch (IOException e) {
            throw new IllegalStateException("Could not delete file", e);
        }
        files.delete(f);
    }

    public byte[] read(StoredFile f) {
        try {
            return Files.readAllBytes(root.resolve(f.getOrgId().toString()).resolve(f.storageKey));
        } catch (IOException e) {
            throw ApiException.notFound("File contents");
        }
    }

    /** Always an attachment with a safe name; never rendered inline (DO-02). */
    public ResponseEntity<byte[]> download(StoredFile f) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(f.getFilename(), StandardCharsets.UTF_8).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(f.getMime()))
                .body(read(f));
    }

    private StoredFile save(byte[] bytes, String originalName, String mime) {
        StoredFile f = new StoredFile();
        f.storageKey = HexFormat.of().formatHex(randomBytes(16));
        f.filename = sanitize(originalName, mime);
        f.mime = mime;
        f.size = bytes.length;
        f.sha256 = sha256(bytes);
        f.uploadedBy = uploader();
        files.saveAndFlush(f); // flush so @TenantId has stamped organization_id before we use it for the path
        try {
            Path dir = root.resolve(f.getOrgId().toString());
            Files.createDirectories(dir);
            Files.write(dir.resolve(f.storageKey), bytes);
        } catch (IOException e) {
            throw new IllegalStateException("Could not store file", e);
        }
        return f;
    }

    /** Magic bytes; Office files are checked inside the zip (DO-01). Null when unknown or refused. */
    public static String sniff(byte[] b) {
        if (b.length >= 5 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F' && b[4] == '-') return PDF;
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return PNG;
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return JPEG;
        if (b.length >= 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4) {
            boolean word = false, excel = false;
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(b))) {
                ZipEntry e;
                int n = 0;
                while ((e = zip.getNextEntry()) != null && n++ < 2000) {
                    String name = e.getName();
                    if (name.endsWith("vbaProject.bin")) return null; // macros: never
                    if (name.equals("word/document.xml")) word = true;
                    if (name.equals("xl/workbook.xml")) excel = true;
                }
            } catch (IOException e) {
                return null;
            }
            return word ? DOCX : excel ? XLSX : null;
        }
        return null;
    }

    private static byte[] reencode(byte[] bytes, String mime, int maxSide) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img == null) throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_FILE", "The image can't be read");
            if (maxSide > 0 && Math.max(img.getWidth(), img.getHeight()) > maxSide) {
                double scale = (double) maxSide / Math.max(img.getWidth(), img.getHeight());
                int w = (int) Math.round(img.getWidth() * scale), h = (int) Math.round(img.getHeight() * scale);
                BufferedImage out = new BufferedImage(w, h, mime.equals(PNG) ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
                Graphics2D g = out.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(img, 0, 0, w, h, null);
                g.dispose();
                img = out;
            } else if (mime.equals(JPEG) && img.getType() != BufferedImage.TYPE_INT_RGB) {
                BufferedImage rgb = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
                rgb.createGraphics().drawImage(img, 0, 0, null);
                img = rgb;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, mime.equals(PNG) ? "png" : "jpg", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_FILE", "The image can't be read");
        }
    }

    private static String sanitize(String name, String mime) {
        String base = name == null ? "file" : Path.of(name.replace('\\', '/')).getFileName().toString();
        base = base.replaceAll("[^A-Za-z0-9._ -]", "_").trim();
        if (base.isEmpty() || base.startsWith(".")) base = "file" + base;
        if (base.length() > 120) base = base.substring(base.length() - 120);
        String ext = switch (mime) {
            case PDF -> ".pdf";
            case JPEG -> ".jpg";
            case PNG -> ".png";
            case DOCX -> ".docx";
            case XLSX -> ".xlsx";
            default -> "";
        };
        return base.toLowerCase().endsWith(ext) ? base : base + ext;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    private static UUID uploader() {
        try {
            return CurrentUser.get().userId();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
