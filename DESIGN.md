# URI Bridge design

A native Android utility for briefly switching away from an attachment flow,
importing a file, and returning to the destination app. Preserve the familiar
platform appearance and keep the screen focused on that job.

The main surface is a toolbar, a compact URI form, and a recycled file list.
Paste and Import are the visible actions. Import-file, delete-all, and About
live in the toolbar menu. File rows open/select on tap and offer a standard
options menu in the launcher. No demo controls, custom navigation, or animations.

Use Android framework widgets, system sans, role-based colors, and sp type.
The existing restrained blue accent and independent light/dark palettes remain.
Body/input text is 16 sp; supporting copy is 14 sp; section headings are 20 sp.
Touch targets are at least 48 dp. The content column caps at 640 dp, scrolls
with the keyboard, and respects system bars, cutouts, and font scaling.

Import progress, cancellation, actionable errors, and storage usage appear
inline. The empty state explains how to import a file. Deletion confirms the
effect on existing links. Detailed storage/privacy information lives in About
and the documentation, keeping the primary screen compact.

Native colors are sRGB resource equivalents of the established blue palette;
Android framework resources do not support OKLCH syntax. Shipped values live in
`res/values/colors.xml` and `res/values-night/colors.xml`.
