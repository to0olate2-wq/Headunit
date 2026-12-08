import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

import org.mapsforge.core.graphics.TileBitmap;
import org.mapsforge.core.model.Tile;
import org.mapsforge.core.util.MercatorProjection;
import org.mapsforge.map.awt.graphics.AwtGraphicFactory;
import org.mapsforge.map.datastore.MapDataStore;
import org.mapsforge.map.layer.cache.InMemoryTileCache;
import org.mapsforge.map.layer.labels.TileBasedLabelStore;
import org.mapsforge.map.layer.renderer.DatabaseRenderer;
import org.mapsforge.map.layer.renderer.RendererJob;
import org.mapsforge.map.model.DisplayModel;
import org.mapsforge.map.reader.MapFile;
import org.mapsforge.map.rendertheme.ExternalRenderTheme;
import org.mapsforge.map.rendertheme.rule.RenderThemeFuture;

/**
 * Renders a few map pictures with the app's offline map style, for checking the look in CI
 * (the app draws offline tiles with the same mapsforge renderer).
 * Usage: java Preview map.map theme.xml out.png lat lon zoom [tilesAcross]
 */
public class Preview {
    public static void main(String[] a) throws Exception {
        File mapFile = new File(a[0]);
        File themeFile = new File(a[1]);
        File out = new File(a[2]);
        double lat = Double.parseDouble(a[3]), lon = Double.parseDouble(a[4]);
        byte zoom = Byte.parseByte(a[5]);
        int n = a.length > 6 ? Integer.parseInt(a[6]) : 4;

        AwtGraphicFactory gf = (AwtGraphicFactory) AwtGraphicFactory.INSTANCE;
        MapDataStore store = new MapFile(mapFile, "en");
        DisplayModel dm = new DisplayModel();
        dm.setUserScaleFactor(1.15f); // same as the app
        RenderThemeFuture theme = new RenderThemeFuture(gf, new ExternalRenderTheme(themeFile), dm);
        new Thread(theme).start();
        DatabaseRenderer r = new DatabaseRenderer(store, gf, new InMemoryTileCache(64), new TileBasedLabelStore(256), true, true, null);

        int ts = dm.getTileSize();
        int cx = MercatorProjection.longitudeToTileX(lon, zoom), cy = MercatorProjection.latitudeToTileY(lat, zoom);
        BufferedImage img = new BufferedImage(n * ts, n * ts, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        for (int j = 0; j < n; j++) for (int i = 0; i < n; i++) {
            Tile t = new Tile(cx - n / 2 + i, cy - n / 2 + j, zoom, ts);
            TileBitmap tb = r.executeJob(new RendererJob(t, store, theme, dm, 1f, false, false));
            if (tb != null) g.drawImage(AwtGraphicFactory.getBitmap(tb), i * ts, j * ts, null);
        }
        g.dispose();
        ImageIO.write(img, "png", out);
        System.out.println("wrote " + out);
        store.close();
    }
}
