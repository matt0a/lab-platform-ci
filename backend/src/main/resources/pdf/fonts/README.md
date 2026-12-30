# Public Sans for the PDF summary

The PDF summary (plan S3.10) embeds Public Sans, the typeface of the screens, as static TrueType files: PDFBox cannot
embed the frontend's variable WOFF2 files. Licence: SIL Open Font License 1.1 (`OFL.txt`, from the same release).

- Release tag: `v2.001` (https://github.com/uswds/public-sans/releases/tag/v2.001)
- Asset URL: https://github.com/uswds/public-sans/releases/download/v2.001/public-sans-v2.001.zip
- Asset SHA-256: `88cacdf7cd03b31af8f1f83e1f51e0eb5a6052565a6c014c90c385f1ff2d13a5`
- Downloaded on 23 Nov 2026. The files below are copied unchanged from the archive's `fonts/ttf/` folder (`OFL.txt`
  from its root).

| File | SHA-256 |
| --- | --- |
| PublicSans-Regular.ttf | b577e9bc9887284e90aae5ad0699689ce36b5cd96207efbec68f77f8aed88379 |
| PublicSans-SemiBold.ttf | 9f537d607dc78450841dc31c401e3c4ba7a0ba7217e8b34c1be684a983806399 |
| PublicSans-Italic.ttf | d77f79eca3f513e0b883ddbd293a3d2bb8fd35453ff74aff4afc6a6a1c6ce8f1 |
| OFL.txt | 157a9e77f7580246e97c769490e2e977ae94399f9d30f4556015c41fe8c28bac |

`PdfFontsTest` checks every checksum above against the files. To change a font, replace the file from a release,
update this table, and run that test.

Measured facts the layout relies on (also checked by `PdfFontsTest`): the digits 0 to 9 do not have equal advance
widths (Regular: 814 to 1295 units of 2000), so table figures are drawn in fixed-width digit cells; the `fi` and `fl`
ligatures, which PDFBox applies through the fonts' Latin GSUB table, have the advance of their two letters (in the
PDF's width array, rounded to 1/1000 em, at most 1/1000 em less), so a string's measured width, the sum of its
characters' advances, is never less than its drawn width.
