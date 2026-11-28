package cn.review.summary;

import cn.review.auth.StudentPrincipal;
import cn.review.common.Api;
import cn.review.common.ApiException;
import cn.review.focus.FocusService;
import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/summary-versions/{version}/checklist")
public class SummaryChecklist {
  private final SummaryService summaries;
  private final FocusService focuses;
  private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+(.+)$");
  private static final Pattern ITEM = Pattern.compile("^\\s*(?:[-*]|\\d+\\.)\\s+(.+)$");

  public SummaryChecklist(SummaryService summaries, FocusService focuses) {
    this.summaries = summaries;
    this.focuses = focuses;
  }

  record Entry(int index, String text, List<Integer> pages, String focusId) {}

  static List<String> checklist(String markdown) {
    var items = new ArrayList<String>();
    boolean inList = false, inCode = false;
    for (String line : markdown.lines().toList()) {
      if (line.startsWith("```")) { inCode = !inCode; continue; }
      if (inCode) continue;
      var heading = HEADING.matcher(line);
      if (heading.matches()) inList = heading.group(1).strip().equals("复习清单");
      else if (inList) {
        var item = ITEM.matcher(line);
        if (item.matches()) items.add(item.group(1).strip());
      }
    }
    return items;
  }

  private record Source(String course, String material, List<String> items,
      Map<String,List<String>> sources, Map<String,Integer> pages) {}

  private Source read(String owner, String version, boolean lock) {
    var row = summaries.row(owner, version, lock);
    if (!"SUCCEEDED".equals(row.get("status"))) throw ApiException.conflict();
    String material = (String)row.get("material_id");
    var meta = summaries.material(owner, material, false);
    Map<String,List<String>> sources = Map.of();
    Map<String,Integer> pages = new HashMap<>();
    if (row.get("checklist_sources") != null) {
      var live = summaries.pages(material);
      if (row.get("source_fingerprint").equals(summaries.fingerprint(meta,live))) {
        sources = summaries.decode(row.get("checklist_sources"), new TypeReference<>() {});
        live.forEach(p -> pages.put(p.slideId(), p.pageNo()));
      }
    }
    return new Source((String)meta.get("course_id"),material,checklist((String)row.get("markdown")),sources,pages);
  }

  @GetMapping
  @Transactional(readOnly=true)
  public Api<?> list(@PathVariable String version, @AuthenticationPrincipal StudentPrincipal user, HttpServletRequest req) {
    var source = read(user.id(),version,false);
    Map<Integer,String> added = new HashMap<>();
    summaries.db.query("SELECT summary_item_no,id FROM focus_items WHERE summary_version_id=? AND deleted_at IS NULL",
        rs -> { added.put(rs.getInt(1),rs.getString(2)); },version);
    List<Entry> items = new ArrayList<>();
    for (String text : source.items()) {
      var pages = source.sources().getOrDefault(text,List.of()).stream().map(source.pages()::get)
          .filter(Objects::nonNull).distinct().sorted().toList();
      int i = items.size();
      items.add(new Entry(i,text,pages,added.get(i)));
    }
    return Api.ok(items,req);
  }

  @PutMapping("/{index}/focus")
  @Transactional
  public Api<?> add(@PathVariable String version, @PathVariable int index,
      @AuthenticationPrincipal StudentPrincipal user, HttpServletRequest req) {
    var source = read(user.id(),version,true);
    if (index < 0 || index >= source.items().size()) throw ApiException.missing();
    String text = source.items().get(index);
    var id = focuses.addSummaryItem(user.id(),source.course(),source.material(),version,index,text,
        source.sources().getOrDefault(text,List.of()));
    return Api.ok(new FocusService.Id(id),req);
  }
}
