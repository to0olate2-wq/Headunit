# Car picture generator

Builds the original 3D premium saloon shown on the home screen (no real brand's design: low body, light bars
front and back, black glass roof, turbine wheels) and renders it with a transparent background in each paint colour.

    npm install three@0.170.0
    python3 render.py out              # side_*, park_*, refl_*, wheel (Playwright + headless Chrome)
    python3 compose.py out parked      # parked_* = three-quarter view + soft floor reflection
    python3 assets.py out parked ../../app/src/main/assets/car   # resize, WebP, tone the wheel

App pictures in `app/src/main/assets/car/` (WebP, quality ~84):
- `side_<colour>.webp` — driving look, side view without wheels, 1120 px wide;
- `wheel.webp` — one wheel, turned at run time, 320 px;
- `parked_<colour>.webp` — parked look, 1000 px wide.

`FRAME`, `WR`, `WF`, `WY`, `TIRE_R` in `premium.js` must match `CarArt` in `PremiumCards.kt`, and the
`contactY / h` printed by `compose.py` must match `PARK_CONTACT`.

## Real-car GLB variant (Sonata)

`glbcar.js` + `index-glb.html` + `render_glb.py` render a real car from a glTF/GLB model through the same
studio, producing the same sprite set (`side_*`, `park_*`, `refl_*`, `wheel`). The GLB is licensed material
and is NOT committed: drop it in as `tools/car3d/model.glb` (gitignored).

    python3 render_glb.py out            # same job list as render.py, page index-glb.html
    python3 compose.py out parked        # unchanged
    python3 assets.py out parked <dst>   # unchanged

What `glbcar.js` does on load: Draco/meshopt decode, rotate the longest horizontal axis to +x (set `FLIP`
if the nose faces -x), scale to `TARGET_L` metres, ground to y=0; find wheel nodes by name (radius outliers
like a steering wheel are dropped); override the main body material with the paint colour; hide wheels plus
anything wholly inside a wheel arch for the side view and back each arch with a dark disc so chassis
hardware never shows. `window.meta` prints the measured `WR / WF / WY / TIRE_R / FRAME` - those and the
`compose.py` contact line must be copied into `CarArt` in `PremiumCards.kt` for the new body.

Per-model checklist: FLIP direction, which mesh is the body paint, lamp positions (HEAD/TAIL), arch backing
disc size, then copy `window.meta` + `parked_meta.json` numbers into the app.
