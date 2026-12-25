"""Unit tests for md2html: the Markdown subset used by the printable user guide."""

import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import md2html  # noqa: E402


class Md2HtmlTest(unittest.TestCase):
    def test_headings_lists_images_tables(self):
        md = "\n".join(
            [
                "# Başlık",
                "",
                "## Alt başlık",
                "",
                "### Üçüncü",
                "",
                "Bir paragraf **kalın** sözcükle.",
                "İkinci satır aynı paragrafta.",
                "",
                "1. Birinci adım",
                "2. İkinci adım",
                "",
                "- Madde",
                "- Öteki madde",
                "",
                "![Kitaplık ekranı](kullanim/img/01.png)",
                "",
                "| Sorun | Çözüm |",
                "|---|---|",
                "| Ses yok | Paketi indirin |",
            ]
        )
        html = md2html.convert(md)
        self.assertIn("<h1>Başlık</h1>", html)
        self.assertIn("<h2>Alt başlık</h2>", html)
        self.assertIn("<h3>Üçüncü</h3>", html)
        self.assertIn(
            "<p>Bir paragraf <strong>kalın</strong> sözcükle.\nİkinci satır aynı paragrafta.</p>",
            html,
        )
        self.assertIn("<ol>\n<li>Birinci adım</li>\n<li>İkinci adım</li>\n</ol>", html)
        self.assertIn("<ul>\n<li>Madde</li>\n<li>Öteki madde</li>\n</ul>", html)
        self.assertIn('<img src="kullanim/img/01.png" alt="Kitaplık ekranı">', html)
        self.assertIn("<th>Sorun</th>", html)
        self.assertIn("<td>Paketi indirin</td>", html)
        self.assertNotIn("|---|", html)

    def test_numbered_list_continues_after_image(self):
        md = "1. Bir\n2. İki\n\n![Ekran](a.png)\n\n3. Üç\n4. Dört"
        html = md2html.convert(md)
        self.assertIn("<ol>\n<li>Bir</li>", html)
        self.assertIn('<ol start="3">\n<li>Üç</li>', html)

    def test_turkish_characters_preserved(self):
        text = "ğüşıöçİĞÜŞÖÇ"
        with tempfile.TemporaryDirectory() as tmp:
            src = os.path.join(tmp, "in.md")
            dst = os.path.join(tmp, "out.html")
            with open(src, "w", encoding="utf-8") as f:
                f.write("# " + text + "\n\n" + text + "\n")
            md2html.main([src, dst])
            with open(dst, encoding="utf-8") as f:
                out = f.read()
        self.assertIn("<h1>" + text + "</h1>", out)
        self.assertIn("<p>" + text + "</p>", out)
        self.assertIn('<meta charset="utf-8">', out)
        self.assertIn('<html lang="tr">', out)

    def test_unknown_syntax_is_text(self):
        md = "> alıntı <b>etiket</b> & `kod` [bağ](http://x)"
        html = md2html.convert(md)
        self.assertIn(
            "<p>&gt; alıntı &lt;b&gt;etiket&lt;/b&gt; &amp; `kod` [bağ](http://x)</p>",
            html,
        )
        self.assertNotIn("<a ", html)
        self.assertNotIn("<blockquote", html)

    def test_image_outside_the_guide_folder_is_rejected(self):
        for src in (
            "https://host/p.png",
            "file:///etc/hosts",
            "//host/p.png",
            "/etc/hosts",
            "../secret.png",
            "kullanim/../../x.png",
            "kullanim/%2e%2e/x.png",
            "kullanim/%2E%2E/%2e%2e/x.png",
            "data:image/png;base64,AAAA",
        ):
            with self.subTest(src=src):
                with self.assertRaises(ValueError):
                    md2html.convert("![x](%s)" % src)

    def test_relative_image_under_the_guide_folder_is_kept(self):
        html = md2html.convert("![x](kullanim/img/01.png)")
        self.assertIn('<img src="kullanim/img/01.png" alt="x">', html)


if __name__ == "__main__":
    unittest.main()
