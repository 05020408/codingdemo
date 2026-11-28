package cn.review.question;

import cn.review.common.ApiException;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.*;
import org.springframework.web.multipart.MultipartFile;

final class ExerciseDocument {
  record Line(String position, String text, boolean numbered) {}

  record Text(String name, String digest, List<Line> lines, List<String> warnings) {}

  private static final int MAX_TEXT = 200_000;
  private final List<Line> lines = new ArrayList<>();
  private final List<String> warnings = new ArrayList<>();
  private int length;

  static Text read(MultipartFile file) {
    String raw = Objects.toString(file.getOriginalFilename(), "").replace('\\', '/');
    String name =
        ApiException.text(
            raw.substring(raw.lastIndexOf('/') + 1).replaceAll("\\p{Cntrl}", ""), "文件名", 1, 255);
    String ext = name.toLowerCase(Locale.ROOT);
    if (!ext.endsWith(".pdf") && !ext.endsWith(".docx"))
      throw new ApiException(415, "UNSUPPORTED_FILE_TYPE", "请选择 PDF 或 DOCX，旧版 DOC 请先另存为 DOCX");
    if (file.getSize() > 20L * 1024 * 1024)
      throw new ApiException(413, "FILE_TOO_LARGE", "习题文件不能超过 20 MiB");
    var doc = new ExerciseDocument();
    try {
      byte[] bytes = file.getBytes();
      if (ext.endsWith(".pdf")) doc.pdf(bytes);
      else doc.word(bytes);
      if (doc.lines.isEmpty())
        throw new ApiException(422, "NO_EXTRACTABLE_TEXT", "没有可提取的文字。请使用文字版文件，扫描页或图片需先转为文字");
      return new Text(
          name,
          HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
          doc.lines,
          doc.warnings);
    } catch (ApiException e) {
      throw e;
    } catch (InvalidPasswordException e) {
      throw new ApiException(422, "ENCRYPTED_DOCUMENT", "请先解除文件密码再导入");
    } catch (Exception e) {
      throw new ApiException(422, "INVALID_DOCUMENT", "无法读取习题文件，请检查格式、密码和文件完整性");
    }
  }

  private void add(String position, String text, boolean numbered) {
    length += text.length() + 1;
    if (length > MAX_TEXT) throw new ApiException(413, "DOCUMENT_TOO_LONG", "单份习题超过 20 万字符，请拆分后导入");
    boolean first = true;
    for (String line : text.split("\\R")) {
      if (line.isBlank()) continue;
      lines.add(new Line(position, line.strip(), numbered && first));
      first = false;
    }
  }

  private void pdf(byte[] bytes) throws IOException {
    try (var pdf = Loader.loadPDF(bytes)) {
      if (!pdf.getCurrentAccessPermission().canExtractContent())
        throw new ApiException(422, "EXTRACTION_DISABLED", "该 PDF 限制提取文字，请提供允许提取的版本");
      int pages = pdf.getNumberOfPages();
      if (pages > 300) throw new ApiException(413, "DOCUMENT_TOO_LONG", "每次最多导入 300 页 PDF，请拆分文件");
      var seen = new BitSet();
      var strip =
          new PDFTextStripper() {
            @Override
            protected void writePage() throws IOException {
              Writer original = output;
              var page = new StringWriter();
              try {
                output = page;
                super.writePage();
              } finally {
                output = original;
              }
              String text = page.toString();
              if (!text.isBlank()) seen.set(getCurrentPageNo());
              add("第 " + getCurrentPageNo() + " 页", text, false);
            }
          };
      strip.setSortByPosition(true);
      strip.writeText(pdf, Writer.nullWriter());
      for (int i = 1; i <= pages; i++) if (!seen.get(i)) warnings.add("第 " + i + " 页没有可提取文字");
    }
  }

  private void word(byte[] bytes) throws IOException {
    // Bound expanded content before POI loads the package parts into memory.
    try (var zip = new java.util.zip.ZipInputStream(new ByteArrayInputStream(bytes))) {
      byte[] buffer = new byte[16384];
      long total = 0;
      int entries = 0;
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        if (++entries > 5000)
          throw new ApiException(413, "DOCUMENT_TOO_LONG", "DOCX 包含过多文件，请拆分后导入");
        long part = 0;
        int n;
        while ((n = zip.read(buffer)) != -1) {
          total += n;
          part += n;
          if (part > 50L * 1024 * 1024 || total > 100L * 1024 * 1024)
            throw new ApiException(413, "DOCUMENT_TOO_LONG", "DOCX 解压后超过处理范围，请拆分后导入");
        }
      }
    }
    try (var doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
      int paragraph = 0, table = 0;
      for (var element : doc.getBodyElements()) {
        if (element instanceof XWPFParagraph p) {
          String pos = "第 " + (++paragraph) + " 段";
          boolean decimal =
              p.getNumID() != null
                  && "decimal".equals(p.getNumFmt())
                  && (p.getNumIlvl() == null || p.getNumIlvl().signum() == 0);
          add(pos, p.getText(), decimal);
        } else if (element instanceof XWPFTable t) {
          table++;
          int row = 0;
          for (var tr : t.getRows()) {
            String pos = "表 " + table + " 第 " + (++row) + " 行";
            for (var cell : tr.getTableCells()) add(pos, cell.getTextRecursively(), false);
          }
        }
      }
      if (!doc.getAllPictures().isEmpty()) warnings.add("文件含图片，图片中的题目或图示请对照原件核对");
    }
  }
}
