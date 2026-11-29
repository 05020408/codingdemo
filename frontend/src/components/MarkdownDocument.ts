import { defineComponent, h, type VNodeChild } from "vue";
import { RouterLink } from "vue-router";

// Build text nodes, never HTML. Only our source-page paths and explicit HTTPS links are active.
function inline(text: string, sourceLink: (path: string) => string, previewAvailable: boolean): VNodeChild[] {
  const tokens = text.split(
    /(\[[^\]\n]+\]\([^\s)]+\)|\*\*[^*\n]+\*\*|`[^`\n]+`)/g,
  );
  return tokens.map((token) => {
    const link = token.match(/^\[([^\]]+)\]\(([^)]+)\)$/);
    if (link) {
      if (/^\/materials\/[a-zA-Z0-9-]+\/read\?page=[1-9][0-9]*$/.test(link[2]!))
        return previewAvailable ? h(RouterLink, { to: sourceLink(link[2]!) }, () => link[1]) : link[1];
      if (/^https:\/\/[^\s<>"'\\]+$/.test(link[2]!))
        return h(
          "a",
          { href: link[2], target: "_blank", rel: "noopener noreferrer" },
          link[1],
        );
      return token;
    }
    if (token.startsWith("**") && token.endsWith("**"))
      return h("strong", token.slice(2, -2));
    if (token.startsWith("`") && token.endsWith("`"))
      return h("code", token.slice(1, -1));
    return token;
  });
}
export default defineComponent({
  name: "MarkdownDocument",
  props: { previewAvailable: {type:Boolean, default:true}, content: { type: String, required: true }, sourceLink: { type: Function as import("vue").PropType<(path: string) => string>, default: (path: string) => path } },
  setup(props, {slots}) {
    return () => {
      const renderInline = (value: string) => inline(value,props.sourceLink,props.previewAvailable);
      let checklist = false, index = 0;
      const nodes: VNodeChild[] = [],
        lines = props.content.replace(/\r/g, "").split("\n");
      let paragraph: string[] = [],
        list: VNodeChild[] = [],
        code: string[] | null = null;
      const flush = () => {
        if (paragraph.length) {
          nodes.push(h("p", renderInline(paragraph.join("\n"))));
          paragraph = [];
        }
        if (list.length) {
          nodes.push(h("ul", list));
          list = [];
        }
      };
      for (const line of lines) {
        if (line.startsWith("```")) {
          flush();
          if (code) {
            nodes.push(h("pre", h("code", code.join("\n"))));
            code = null;
          } else code = [];
          continue;
        }
        if (code) {
          code.push(line);
          continue;
        }
        const heading = line.match(/^(#{1,6})\s+(.+)$/),
          item = line.match(/^\s*(?:[-*]|\d+\.)\s+(.+)$/);
        if (heading) {
          flush();
          checklist = heading[2]!.trim() === "复习清单";
          nodes.push(
            h(`h${Math.min(heading[1]!.length + 1, 6)}`, renderInline(heading[2]!)),
          );
        } else if (item) {
          if (paragraph.length) flush();
          const children = renderInline(item[1]!);
          if (checklist && slots.checklist) {
            const number = index++;
            list.push(h("li", {id: "check-" + number, class: "summary-check-row"}, [
              h("span", children), ...slots.checklist({ index: number, text: item[1]!.trim() })
            ]));
          } else list.push(h("li", children));
        } else if (!line.trim()) flush();
        else {
          if (list.length) flush();
          paragraph.push(line);
        }
      }
      flush();
      if (code) nodes.push(h("pre", h("code", code.join("\n"))));
      return h("article", { class: "summary-prose" }, nodes);
    };
  },
});
