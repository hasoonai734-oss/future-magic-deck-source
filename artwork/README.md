# Artwork

`future-magic-deck-logo-source.jpg` is Future Magic Deck's logo: a purple dragon with the UAE flag on
its chest and wings, holding an original handheld game console, on a navy rounded square. It is the
source for every logo in the app; `tools/branding/make_logo.py` turns it into:

- `app/src/main/res/mipmap-*/ic_launcher_foreground.png` / `ic_launcher_background.png`: the adaptive
  launcher icon (the art at 80% of the 108dp layer, edges feathered into a navy radial background, so
  the dragon's face and the handheld sit well inside the safe zone). The `_light` pair backs the
  light launcher icon users can pick in Settings (rounded art on lavender).
- `mipmap-*/ic_launcher.png` and `ic_launcher_round.png`: legacy square and round icons.
- `drawable-nodpi/logo.png`: the rounded-square logo (512 px) used in the app (loading screen,
  library, HUD, About, on-screen Steam button).
- `future-magic-deck-icon-512.png`, `future-magic-deck-feature-graphic.png` (1024x500) and
  `future-magic-deck-social-preview.png` (1280x640): store and repository graphics.

`drawable/ic_stat_session.xml` (notifications) and `drawable/ic_launcher_monochrome.xml` (themed
icon) are a hand-drawn white silhouette of the dragon's head, wings and the handheld.

The Steam startup movies are rendered by `boot-animation-source/render_dragon.py`.
