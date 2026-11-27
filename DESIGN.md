# File Bridge design

A native Android utility for briefly switching away from an attachment flow,
importing a file, and returning to the destination app. Preserve the familiar
platform appearance and keep the screen focused on that job.

Share and Open with both stage a single private copy. The system file picker
browses those copies through a read-only document provider.

The main surface is a toolbar, a brief explanation of the handoff, an **Import a
file** button, and a recycled file list. Delete-all and About live in the toolbar
menu. File rows open in another app on tap and offer a standard options menu.

Use Android framework widgets, system sans, role-based colors, and sp type.
The existing restrained blue accent and independent light/dark palettes remain.
Body text is 16 sp; supporting copy is 14 sp; section headings are 20 sp.
Touch targets are at least 48 dp. The content column caps at 640 dp, scrolls,
and respects system bars, cutouts, and font scaling.

Import progress, cancellation, actionable errors, and storage usage appear
inline. The empty state explains how to import a file. Deletion confirms the
effect on existing links. Detailed storage/privacy information lives in About
and the documentation, keeping the primary screen compact.

Native colors are sRGB resource equivalents of the established blue palette;
Android framework resources do not support OKLCH syntax. Shipped values live in
`res/values/colors.xml` and `res/values-night/colors.xml`.
