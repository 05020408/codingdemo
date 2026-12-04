package cn.review;

import static org.assertj.core.api.Assertions.*;

import cn.review.common.ApiException;
import cn.review.material.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

class PreviewConverterTest {
  @TempDir Path directory;

  @Test
  void outlinedHeadingUsesOnlyEvidenceUniqueToItsSlide() throws Exception {
    var first = new PptTextExtractor.SlideText(1, 1, false, null, "Outlined title\nShared footer\nAlpha evidence");
    var second = new PptTextExtractor.SlideText(2, 2, false, null, "Another title\nShared footer\nBeta evidence");
    try (var document = new PDDocument()) {
      for (var label : List.of("Alpha evidence", "Beta evidence")) {
        var page = new PDPage();
        document.addPage(page);
        try (var content = new PDPageContentStream(document, page)) {
          content.beginText();
          content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
          content.newLineAtOffset(40, 600);
          content.showText("Shared footer " + label);
          content.endText();
        }
      }
      document.save(directory.resolve("preview.pdf").toFile());
    }
    var converter = new PreviewConverter("", 120);
    var rendered = new ArrayList<Integer>();
    converter.verifyAndRender(directory, List.of(first, second), rendered::add);
    assertThat(rendered).containsExactly(1, 2);
    Path swapped = Files.createDirectory(directory.resolve("swapped"));
    Files.copy(directory.resolve("preview.pdf"), swapped.resolve("preview.pdf"));
    assertThatThrownBy(() -> converter.verifyAndRender(swapped, List.of(second, first), i -> {}))
        .isInstanceOf(ApiException.class).hasMessageContaining("不一致");
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "CONVERTER_PATH", matches = ".+")
  void nativeConverterPreservesHiddenAndBlankPages() throws Exception {
    var source = directory.resolve("sample.pptx");
    Files.write(source, MaterialFixtures.deck(true));
    var slides = new PptTextExtractor().extract(Files.newInputStream(source));
    assertThat(slides.get(1).hidden()).isTrue();
    var progress = new ArrayList<Integer>();
    // Production work paths contain both a job UUID and a lease UUID, sometimes under a long workspace name.
    Path work = directory.resolve("课件预览验收目录").resolve("work").resolve(java.util.UUID.randomUUID().toString())
        .resolve(java.util.UUID.randomUUID().toString());

    new PreviewConverter(System.getenv("CONVERTER_PATH"), 120)
        .convert(source, work, slides, progress::add);
    assertThat(progress).containsExactly(1, 2, 3, 4);
    for (int i = 1; i <= 4; i++) {
      assertThat(Files.size(work.resolve("page-" + i + ".png"))).isPositive();
      assertThat(Files.size(work.resolve("thumb-" + i + ".png"))).isPositive();
    }
  }

  @Test
  void wrongPageMappingIsRejectedBeforePublishing() throws Exception {
    try (var doc = new PDDocument()) {
      doc.addPage(new PDPage());
      doc.save(directory.resolve("preview.pdf").toFile());
    }
    var slides =
        new PptTextExtractor()
            .extract(new java.io.ByteArrayInputStream(MaterialFixtures.deck(true)));
    assertThatThrownBy(
            () -> new PreviewConverter("", 120).verifyAndRender(directory, slides, i -> {}))
        .isInstanceOf(ApiException.class)
        .hasMessageContaining("不一致");
    assertThat(directory.resolve("page-1.png")).doesNotExist();
    Files.delete(directory.resolve("preview.pdf"));
    try (var doc = new PDDocument()) {
      for (int i = 0; i < 4; i++) doc.addPage(new PDPage());
      doc.save(directory.resolve("preview.pdf").toFile());
    }
    assertThatThrownBy(
            () -> new PreviewConverter("", 120).verifyAndRender(directory, slides, i -> {}))
        .isInstanceOf(ApiException.class)
        .hasMessageContaining("不一致");
  }
}
