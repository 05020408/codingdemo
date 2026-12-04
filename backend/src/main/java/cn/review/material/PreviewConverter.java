package cn.review.material;

import cn.review.common.ApiException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

@Component
public class PreviewConverter {
  private final String executable;
  private final int timeoutSeconds;

  public PreviewConverter(
      @Value("${app.material.converter:}") String executable,
      @Value("${app.material.convert-timeout-seconds:120}") int timeoutSeconds) {
    this.executable = executable;
    this.timeoutSeconds = timeoutSeconds;
  }

  public void convert(
      Path source, Path work, List<PptTextExtractor.SlideText> slides, IntConsumer progress)
      throws Exception {
    if (executable.isBlank() || !Files.isRegularFile(Path.of(executable)))
      throw new ApiException(503, "CONVERTER_NOT_CONFIGURED", "预览转换服务尚未配置，配置后可重试；原件仍可下载");
    Files.createDirectories(work);
    // LibreOffice creates deeply nested files in its profile. Keep it independent of the storage path.
    Path profile = Files.createTempDirectory("zj-lo-");
    try {
      exportPdf(source, work, profile, null);
    } finally {
      FileSystemUtils.deleteRecursively(profile);
    }
    Path pdf = work.resolve(source.getFileName().toString().replaceFirst("(?i)\\.pptx$", ".pdf"));
    if (!Files.isRegularFile(pdf) || Files.size(pdf) > 200L * 1024 * 1024)
      throw new ApiException(422, "CONVERSION_FAILED", "未生成可用 PDF，或结果超过处理限制");
    if (!pdf.getFileName().toString().equals("preview.pdf"))
      Files.move(pdf, work.resolve("preview.pdf"));
    verifyAndRender(work, slides, progress, source);
  }

  private void exportPdf(Path source, Path work, Path profile, Integer onlyPage) throws Exception {
    String filter =
        "pdf:impress_pdf_Export:{\"ExportHiddenSlides\":{\"type\":\"boolean\",\"value\":\"true\"},\"ExportNotesPages\":{\"type\":\"boolean\",\"value\":\"false\"}}";
    if (onlyPage != null) filter = filter.substring(0, filter.length() - 1)
        + ",\"PageRange\":{\"type\":\"string\",\"value\":\"" + onlyPage + "\"}}";
    if (System.getProperty("os.name").startsWith("Windows")) filter = filter.replace("\"", "\\\"");
    // No shell: each argument is separate, including untrusted input's server-generated path.
    Process process =
        new ProcessBuilder(
                executable,
                "-env:UserInstallation=" + profile.toUri(),
                "--headless",
                "--convert-to",
                filter,
                "--outdir",
                work.toString(),
                source.toString())
            .redirectErrorStream(true)
            .redirectOutput(work.resolve("converter.log").toFile())
            .start();
    try {
      if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS))
        throw new ApiException(504, "CONVERSION_TIMEOUT", "课件转换超时，请稍后重试或拆分较大的课件");
      if (process.exitValue() != 0)
        throw new ApiException(422, "CONVERSION_FAILED", "课件转换失败，请检查课件后重试");
    } finally {
      if (process.isAlive()) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        process.waitFor(10, TimeUnit.SECONDS);
      }
    }
  }

  public void verifyAndRender(
      Path work, List<PptTextExtractor.SlideText> slides, IntConsumer progress) throws Exception {
    verifyAndRender(work, slides, progress, null);
  }

  private void verifyAndRender(Path work, List<PptTextExtractor.SlideText> slides,
      IntConsumer progress, Path source) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(300);
    long total = 0;
    try (var document = Loader.loadPDF(work.resolve("preview.pdf").toFile())) {
      if (document.getNumberOfPages() != slides.size()) throw mapping();
      var stripper = new PDFTextStripper();
      var renderer = new PDFRenderer(document);
      renderer.setSubsamplingAllowed(true);
      String python = System.getenv("PREVIEW_PYTHON");
      boolean nativeRender = python != null && !python.isBlank();
      if (nativeRender) renderPdf(work, deadline, python, work.resolve("preview.pdf"), slides.size());
      for (int i = 0; i < slides.size(); i++) {
        if (System.nanoTime() > deadline)
          throw new ApiException(504, "RENDER_TIMEOUT", "页面渲染超时，请稍后重试");
        String text;
        if (nativeRender) text = Files.readString(work.resolve("text-" + (i + 1) + ".txt"));
        else {
          stripper.setStartPage(i + 1);
          stripper.setEndPage(i + 1);
          text = stripper.getText(document);
        }
        String extracted = text.replaceAll("\\s+", "");
        String first =
            slides
                .get(i)
                .text()
                .lines()
                .filter(s -> !s.isBlank())
                .findFirst()
                .orElse("")
                .replaceAll("\\s+", "");
        String anchor = first.substring(0, Math.min(12, first.length()));
        boolean needsVisualCheck = !anchor.isEmpty() && !extracted.contains(anchor)
            && !matchesDistinctLine(slides, i, extracted);
        var box = document.getPage(i).getCropBox();
        double width = box.getWidth(), height = box.getHeight();
        if (!Double.isFinite(width)
            || !Double.isFinite(height)
            || width < 1
            || height < 1
            || width > 20000
            || height > 20000) throw mapping();
        float scale = (float) Math.min(1600 / width, 1200 / height);
        Path page = work.resolve("page-" + (i + 1) + ".png");
        java.awt.image.BufferedImage image;
        if (!nativeRender) {
          if (needsVisualCheck) throw mapping();
          image = renderer.renderImage(i, scale);
          ImageIO.write(image, "PNG", page.toFile());
        } else {
          image = ImageIO.read(page.toFile());
          if (image == null) throw mapping();
          if (needsVisualCheck && (source == null ||
              !matchesOriginalPage(source, work, deadline, python, i + 1, image))) throw mapping();
        }
        double small = Math.min(240.0 / image.getWidth(), 180.0 / image.getHeight());
        var thumbnail =
            new java.awt.image.BufferedImage(
                Math.max(1, (int) (image.getWidth() * small)),
                Math.max(1, (int) (image.getHeight() * small)),
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics = thumbnail.createGraphics();
        graphics.setRenderingHint(
            java.awt.RenderingHints.KEY_INTERPOLATION,
            java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(image, 0, 0, thumbnail.getWidth(), thumbnail.getHeight(), null);
        graphics.dispose();
        Path thumb = work.resolve("thumb-" + (i + 1) + ".png");
        ImageIO.write(thumbnail, "PNG", thumb.toFile());
        image.flush();
        thumbnail.flush();
        total += Files.size(page) + Files.size(thumb);
        if (total > 200L * 1024 * 1024)
          throw new ApiException(422, "RENDER_LIMIT", "预览结果过大，请拆分课件后重试");
        progress.accept(i + 1);
      }
    } catch (StackOverflowError recursivePdfResources) {
      throw new ApiException(422, "PDF_RENDER_FAILED", "PDF 资源存在循环，请配置独立预览渲染器后重试");
    }
  }

  // When the exporter outlines visible lettering, compare with an independent export
  // restricted to this exact source page before publishing the full-deck rendering.
  private boolean matchesOriginalPage(Path source, Path work, long deadline, String python,
      int page, java.awt.image.BufferedImage actual) throws Exception {
    Path proof = Files.createTempDirectory(work, "proof-");
    Path profile = Files.createTempDirectory("zj-lo-");
    try {
      exportPdf(source, proof, profile, page);
      Path pdf = proof.resolve(source.getFileName().toString().replaceFirst("(?i)\\.pptx$", ".pdf"));
      try (var reference = Loader.loadPDF(pdf.toFile())) {
        if (reference.getNumberOfPages() != 1) return false;
      }
      renderPdf(proof, deadline, python, pdf, 1);
      var expected = ImageIO.read(proof.resolve("page-1.png").toFile());
      if (expected == null || expected.getWidth() != actual.getWidth()
          || expected.getHeight() != actual.getHeight()) return false;
      for (int y = 0; y < expected.getHeight(); y++)
        if (!Arrays.equals(expected.getRGB(0, y, expected.getWidth(), 1, null, 0, expected.getWidth()),
            actual.getRGB(0, y, actual.getWidth(), 1, null, 0, actual.getWidth()))) return false;
      return true;
    } finally {
      FileSystemUtils.deleteRecursively(profile);
      FileSystemUtils.deleteRecursively(proof);
    }
  }

  private void renderPdf(Path work, long deadline, String python, Path pdf, int expectedPages)
      throws Exception {
    Path helper = work.resolve("render_pdf.py");
    try (var stream = Objects.requireNonNull(getClass().getResourceAsStream("/render_pdf.py"))) {
      Files.copy(stream, helper);
    }
    var process = new ProcessBuilder(python, "-I", helper.getFileName().toString(),
        pdf.getFileName().toString(), Integer.toString(expectedPages))
        .directory(work.toFile()).redirectErrorStream(true)
        .redirectOutput(work.resolve("render.log").toFile()).start();
    try {
      if (!process.waitFor(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
        throw new ApiException(504, "RENDER_TIMEOUT", "页面渲染超时，请稍后重试");
      if (process.exitValue() == 2) throw mapping();
      if (process.exitValue() == 3) throw new ApiException(422, "RENDER_LIMIT", "预览结果过大，请拆分课件后重试");
      if (process.exitValue() != 0)
        throw new ApiException(422, "PDF_RENDER_FAILED", "无法读取课件原页");
    } finally {
      if (process.isAlive()) process.destroyForcibly();
    }
  }

  // A decorative first heading can be exported as paths. Require another textual
  // anchor unique to this source slide before accepting its PDF page.
  private boolean matchesDistinctLine(List<PptTextExtractor.SlideText> slides, int index, String extracted) {
    for (String line : slides.get(index).text().lines().toList()) {
      String compact = line.replaceAll("\\s+", "");
      if (compact.length() < 6) continue;
      String anchor = compact.substring(0, Math.min(24, compact.length()));
      if (extracted.contains(anchor) && slides.stream().filter(s ->
          s.text().replaceAll("\\s+", "").contains(anchor)).limit(2).count() == 1) return true;
    }
    return false;
  }

  private ApiException mapping() {
    return new ApiException(422, "PAGE_MAPPING_FAILED", "预览页数或页面文字与原课件不一致，本次结果未发布，请检查原件后重试");
  }
}
