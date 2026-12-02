package dev.justaclient.ui;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import dev.justaclient.Justaclient;
import dev.justaclient.anim.Colors;
import dev.justaclient.common.hum.HumLink;
import dev.justaclient.common.hum.HumState;
import dev.justaclient.config.JacConfig;
import dev.justaclient.feature.impl.GuiSoundsFeature;
import dev.justaclient.media.AlbumArt;
import dev.justaclient.render.Draw;
import dev.justaclient.render.Icons;
import dev.justaclient.render.SmoothTexture;
import dev.justaclient.render.text.JacText;
import dev.justaclient.ui.widget.InputBox;
import dev.justaclient.ui.widget.Scroller;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.ResourceLocation;
import org.jspecify.annotations.Nullable;

/**
 * The Hum player: everything the Hum background music player can do, from inside the game. Playlists (the folders in
 * Hum's music folder, and .m3u files) down the left, the songs of the one being looked at on the right, and along the
 * bottom what is playing with seek, previous / play / next, shuffle, repeat and volume. It talks to Hum over
 * {@link HumLink}, so every click is acted on at once.
 */
public final class HumScreen extends JacScreen {
	private static final ResourceLocation COVER = Justaclient.id("hum/cover");
	private static final float PAD = 12f;
	private static final float LIST_ROW = 17f;
	private static final float SONG_ROW = 16f;
	private static final float BAR_H = 46f;
	private static final float ART = 34f;
	/** A view of the list Hum is playing through when that is neither a playlist nor all the songs. */
	private static final String QUEUE = "\u0000queue";

	private static @Nullable SmoothTexture coverTexture;
	/** The picture the texture holds, and the one being decoded for it. */
	private static String shownCover = "";
	private static String loadingCover = "";
	private static volatile @Nullable Decoded decoded;

	private record Decoded(String id, @Nullable AlbumArt art) {
	}

	private record Row(int index, HumLink.Track track) {
	}

	private final HumLink link = HumLink.system();
	private final InputBox search = new InputBox("", 40, "Search these songs", Icons.SEARCH);
	private final Scroller listScroll = new Scroller();
	private final Scroller songScroll = new Scroller();
	private boolean retained;
	/** The list being looked at: a playlist's name, empty for all the songs, {@link #QUEUE}, or null until Hum answers. */
	private @Nullable String viewing;
	/** True once the songs being looked at have been scrolled to the one playing. */
	private boolean revealed;
	private int accent = JacConfig.accent();
	private boolean seeking;
	private float seekAt;
	private boolean settingVolume;
	private int volumeAt;
	private long volumeHeldUntil;

	private float px;
	private float py;
	private float pw;
	private float ph;
	private float top;
	private float bottom;
	private float listX;
	private float listW;
	private float songX;
	private float songW;
	private float songTop;
	private float barX;
	private float barY;
	private float barW;
	private float infoW;
	private float sideW;
	private float seekX;
	private float seekW;
	private float volumeX;
	private float volumeW;

	public HumScreen(@Nullable Screen parent) {
		super("Hum", parent);
	}

	/** Hum is a Windows program; elsewhere the screen has nothing to talk to (except the pretend one, for a look). */
	public static boolean available() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") || Boolean.getBoolean("justaclient.humDemo");
	}

	@Override
	protected void setup() {
		if (!retained) {
			retained = true;
			link.retain();
			link.wantPlaylists(true);
			link.pollEvery(120);
		}
	}

	@Override
	public void removed() {
		if (retained) {
			retained = false;
			link.wantPlaylists(false);
			link.viewNothing();
			link.pollEvery(250);
			link.release();
		}
		super.removed();
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private void layout() {
		pw = Math.min(640f, width - 24f);
		ph = Math.min(380f, height - 24f);
		px = (width - pw) / 2f;
		py = (height - ph) / 2f;
		barX = px + PAD;
		barW = pw - PAD * 2;
		barY = py + ph - PAD - BAR_H;
		top = py + 40f;
		bottom = barY - 8f;
		listX = px + PAD;
		listW = Math.max(120f, Math.min(170f, pw * 0.28f));
		songX = listX + listW + 8f;
		songW = px + pw - PAD - songX;
		songTop = top + 20f;
		search.place(px + pw - PAD - 172, py + 12, 140);
		infoW = Math.max(110f, barW * 0.3f);
		sideW = Math.max(108f, barW * 0.24f);
		float middle = barW - infoW - sideW;
		seekW = Math.max(60f, middle - 64f);
		seekX = barX + infoW + (middle - seekW) / 2f;
		volumeW = sideW - 44f;
		volumeX = barX + barW - 8f - volumeW - 20f;
	}

	// What is shown.

	/** Decides which list to look at when none has been chosen yet: the one that is playing. */
	private void follow(@Nullable HumState state) {
		if (viewing != null || state == null) {
			return;
		}
		viewing = switch (state.scope()) {
			case "playlist" -> state.playlist();
			case "files" -> QUEUE;
			default -> "";
		};
		ask();
	}

	private void ask() {
		String v = viewing;
		if (v == null) {
			return;
		}
		if (v.equals(QUEUE)) {
			link.viewQueue();
		} else {
			link.view(v);
		}
		revealed = false;
		songScroll.scrollTo(0);
		songScroll.snap();
	}

	private void show(String list) {
		if (!list.equals(viewing)) {
			viewing = list;
			search.set("");
			ask();
		}
	}

	/** The songs of the list being looked at, if they are the ones that have arrived. */
	private HumLink.@Nullable TrackList songs() {
		HumLink.TrackList have = link.tracks();
		String v = viewing;
		if (have == null || v == null) {
			return null;
		}
		boolean queue = v.equals(QUEUE);
		return have.queue() == queue && (queue || have.name().equalsIgnoreCase(v)) ? have : null;
	}

	private List<Row> rows(HumLink.@Nullable TrackList list) {
		List<Row> out = new ArrayList<>();
		if (list == null) {
			return out;
		}
		String q = search.get().trim().toLowerCase(Locale.ROOT);
		for (int i = 0; i < list.tracks().size(); i++) {
			HumLink.Track t = list.tracks().get(i);
			if (q.isEmpty() || t.title().toLowerCase(Locale.ROOT).contains(q) || t.artist().toLowerCase(Locale.ROOT).contains(q)) {
				out.add(new Row(i, t));
			}
		}
		return out;
	}

	/** Whether the list being looked at is the one Hum is playing through. */
	private boolean viewingPlaying(@Nullable HumState state) {
		String v = viewing;
		if (state == null || v == null) {
			return false;
		}
		return v.equals(QUEUE) ? state.scope().equals("files") : state.playing(v);
	}

	private String viewTitle() {
		String v = viewing;
		if (v == null) {
			return "";
		}
		return v.equals(QUEUE) ? "Playing now" : v.isEmpty() ? "All songs" : v.replace("/", "  /  ");
	}

	private static String time(long ms) {
		long s = Math.max(0, ms) / 1000;
		return s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format("%d:%02d", s / 60, s % 60);
	}

	// The cover.

	private void cover(@Nullable HumState state) {
		HumLink.Cover cover = link.cover();
		String want = state != null && state.hasCover() && cover != null && cover.id().equals(state.cover()) ? cover.id() : "";
		Decoded done = decoded;
		if (done != null && done.id().equals(want) && !want.equals(shownCover)) {
			upload(done.art());
			shownCover = done.art() == null ? "" : want;
			accent = done.art() == null ? JacConfig.accent() : done.art().accent();
		} else if (want.isEmpty()) {
			shownCover = "";
		} else if (!want.equals(shownCover) && !want.equals(loadingCover) && cover != null) {
			// Decoding a picture takes a few milliseconds: not on the thread that draws.
			loadingCover = want;
			byte[] image = cover.image();
			CompletableFuture.runAsync(() -> decoded = new Decoded(want, AlbumArt.decode(image)));
		}
	}

	private static void upload(@Nullable AlbumArt art) {
		if (art == null) {
			return;
		}
		if (coverTexture == null) {
			coverTexture = new SmoothTexture(() -> "Justaclient Hum cover", AlbumArt.COVER, AlbumArt.COVER);
			Minecraft.getInstance().getTextureManager().register(COVER, coverTexture);
		}
		NativeImage pixels = coverTexture.getPixels();
		if (pixels == null) {
			return;
		}
		// Rounded corners are baked into the picture, at the size it is drawn.
		int n = AlbumArt.COVER;
		float r = 5f * n / ART;
		for (int y = 0; y < n; y++) {
			for (int x = 0; x < n; x++) {
				float cx = Math.max(r - (x + 0.5f), Math.max(0f, x + 0.5f - (n - r)));
				float cy = Math.max(r - (y + 0.5f), Math.max(0f, y + 0.5f - (n - r)));
				float a = cx <= 0f || cy <= 0f ? 1f : Math.max(0f, Math.min(1f, 0.5f - ((float) Math.sqrt(cx * cx + cy * cy) - r)));
				dev.justaclient.render.LegacyImages.pixel(pixels, x, y, (int) (a * 255f) << 24 | (art.cover()[y * n + x] & 0xFFFFFF));
			}
		}
		coverTexture.upload();
	}

	// Drawing.

	@Override
	protected void draw(GuiGraphics g, int mx, int my, float t) {
		layout();
		float a = t;
		HumState state = link.state();
		follow(state);
		cover(state);
		int tint = state != null && state.hasTrack() && !shownCover.isEmpty() ? accent : JacConfig.accent();

		Draw.panel(g, px, py + (1f - t) * 8f, pw, ph, a);
		JacText.icon(g, Icons.MUSIC, px + PAD, py + PAD + 1, 10f, Colors.fade(tint, a));
		JacText.draw(g, "Hum", px + PAD + 15, py + PAD, Colors.fade(Theme.TEXT, a), Theme.TITLE, JacText.Weight.SEMIBOLD);
		String under = state == null ? "Not running" : link.playlists().size() + (link.playlists().size() == 1 ? " playlist · " : " playlists · ") + link.allCount()
			+ (link.allCount() == 1 ? " song" : " songs");
		JacText.draw(g, under, px + PAD + 15, py + PAD + 12, Colors.fade(Theme.TEXT_DIM, a), Theme.SMALL, JacText.Weight.REGULAR);
		JacText.icon(g, Icons.X, px + pw - PAD - 11, py + 14, 8f, Colors.fade(closeHit(mx, my) ? Theme.TEXT : Theme.TEXT_DIM, a));
		if (state == null) {
			absent(g, a);
			bar(g, null, tint, mx, my, a * 0.45f);
			return;
		}
		search.draw(g, mx, my, a);
		boolean overRescan = rescanHit(mx, my);
		Draw.rect(g, search.x - 20, search.y, 16, 16, 5f, Colors.fade(overRescan ? Theme.CONTROL_HOVER : Theme.CONTROL, a));
		JacText.icon(g, Icons.REFRESH_CW, search.x - 16, search.y + 4, 8f, Colors.fade(overRescan ? Theme.TEXT : Theme.TEXT_DIM, a));

		playlists(g, state, tint, mx, my, a);
		songs(g, state, tint, mx, my, a);
		bar(g, state, tint, mx, my, a);
		if (overRescan) {
			hint(g, "Look for new songs and playlists", mx, my, a);
		}
	}

	private void absent(GuiGraphics g, float a) {
		float cx = px + pw / 2f;
		float cy = (top + bottom) / 2f - 24f;
		JacText.icon(g, Icons.DISC_3, cx - 11, cy - 14, 22f, Colors.fade(Theme.TEXT_DIM, a * 0.8f));
		JacText.drawCentered(g, "Hum is not running", cx, cy + 16, Colors.fade(Theme.TEXT, a), Theme.TITLE, JacText.Weight.SEMIBOLD);
		String[] lines = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")
			? new String[] {"Hum is a small music player with no window that plays the songs in its own folder.",
				"Start hum.exe (or start.bat beside it) and this screen fills in by itself.",
				"If it is running and still not seen, set  control = on  in hum.ini and restart Hum."}
			: new String[] {"Hum is a small background music player for Windows.", "On this computer there is nothing for this screen to control."};
		for (int i = 0; i < lines.length; i++) {
			JacText.drawCentered(g, lines[i], cx, cy + 32 + i * 10f, Colors.fade(Theme.TEXT_DIM, a), Theme.LABEL, JacText.Weight.REGULAR);
		}
	}

	private void playlists(GuiGraphics g, HumState state, int tint, int mx, int my, float a) {
		List<HumLink.Playlist> lists = link.playlists();
		Draw.rect(g, listX, top, listW, bottom - top, 6f, Colors.fade(Theme.CONTROL, a * 0.6f));
		listScroll.setMax((lists.size() + 1) * LIST_ROW + 6f - (bottom - top));
		float s = listScroll.get();
		dev.justaclient.render.LegacyImages.enableScissor(g, (int) listX, (int) top, (int) (listX + listW), (int) bottom);
		for (int i = -1; i < lists.size(); i++) {
			float y = top + 3f + (i + 1) * LIST_ROW - s;
			if (y + LIST_ROW < top || y > bottom) {
				continue;
			}
			HumLink.Playlist list = i < 0 ? null : lists.get(i);
			String name = list == null ? "" : list.name();
			boolean looking = name.equals(viewing);
			boolean playing = state.playing(name);
			boolean hot = mx >= listX && mx < listX + listW && my >= y && my < y + LIST_ROW && my >= top && my < bottom;
			if (looking || hot) {
				Draw.rect(g, listX + 3, y, listW - 6, LIST_ROW - 1, 4f, Colors.fade(looking ? Colors.withAlpha(tint, 0x48) : Theme.CONTROL_HOVER, a));
			}
			float indent = list == null ? 0f : Math.min(3, list.depth()) * 8f;
			float tx = listX + 9 + indent;
			Icons icon = list == null ? Icons.MUSIC : list.depth() > 0 ? Icons.FOLDER_OPEN : Icons.LIST;
			JacText.icon(g, icon, tx, y + 5, 7f, Colors.fade(playing ? tint : Theme.TEXT_DIM, a));
			String count = Integer.toString(list == null ? link.allCount() : list.count());
			float cw = JacText.width(count, Theme.SMALL, JacText.Weight.REGULAR);
			String label = list == null ? "All songs" : list.shortName();
			JacText.draw(g, fit(label, Theme.LABEL, JacText.Weight.SEMIBOLD, listX + listW - 12 - cw - 6 - (tx + 11)), tx + 11, y + 4.5f,
				Colors.fade(playing ? Colors.lerp(tint, 0xFFFFFFFF, 0.35f) : looking ? Theme.TEXT : Colors.lerp(Theme.TEXT_DIM, Theme.TEXT, 0.5f), a), Theme.LABEL,
				looking || playing ? JacText.Weight.SEMIBOLD : JacText.Weight.REGULAR);
			if (hot) {
				// Play this list from its start.
				boolean onPlay = mx >= listX + listW - 22;
				Draw.circle(g, listX + listW - 13, y + LIST_ROW / 2f - 0.5f, 6f, Colors.fade(onPlay ? tint : Theme.CONTROL_HOVER, a));
				JacText.icon(g, Icons.PLAY, listX + listW - 16, y + 5.5f, 6f, Colors.fade(0xFFFFFFFF, a));
			} else {
				JacText.draw(g, count, listX + listW - 9 - cw, y + 5.5f, Colors.fade(Theme.TEXT_DIM, a * 0.85f), Theme.SMALL, JacText.Weight.REGULAR);
			}
		}
		g.disableScissor();
	}

	private void songs(GuiGraphics g, HumState state, int tint, int mx, int my, float a) {
		HumLink.TrackList list = songs();
		List<Row> rows = rows(list);
		boolean current = viewingPlaying(state);
		JacText.draw(g, fit(viewTitle(), Theme.LABEL + 1.5f, JacText.Weight.SEMIBOLD, songW - 130), songX + 2, top + 2, Colors.fade(Theme.TEXT, a),
			Theme.LABEL + 1.5f, JacText.Weight.SEMIBOLD);
		if (list != null) {
			String count = search.get().isBlank() ? list.tracks().size() + (list.tracks().size() == 1 ? " song" : " songs")
				: rows.size() + " of " + list.tracks().size();
			float tw = JacText.width(fit(viewTitle(), Theme.LABEL + 1.5f, JacText.Weight.SEMIBOLD, songW - 130), Theme.LABEL + 1.5f, JacText.Weight.SEMIBOLD);
			JacText.draw(g, count, Math.round(songX + 8 + tw), top + 4, Colors.fade(Theme.TEXT_DIM, a), Theme.SMALL, JacText.Weight.REGULAR);
		}
		if (list != null && !list.tracks().isEmpty() && !QUEUE.equals(viewing)) {
			boolean hot = playAllHit(mx, my);
			Draw.rect(g, songX + songW - 58, top, 58, 15, 7.5f, Colors.fade(hot ? Colors.lerp(tint, 0xFFFFFFFF, 0.15f) : Colors.withAlpha(tint, 0xC0), a));
			JacText.icon(g, Icons.PLAY, songX + songW - 50, top + 4.5f, 6f, Colors.fade(0xFFFFFFFF, a));
			JacText.draw(g, "Play all", songX + songW - 41, top + 4, Colors.fade(0xFFFFFFFF, a), Theme.SMALL + 0.5f, JacText.Weight.SEMIBOLD);
		}

		float view = bottom - songTop;
		songScroll.setMax(rows.size() * SONG_ROW - view);
		if (list != null && !revealed) {
			// Open on the song that is playing, a few rows down from the top.
			revealed = true;
			if (current && search.get().isBlank()) {
				songScroll.scrollTo(state.index() * SONG_ROW - SONG_ROW * 3);
				songScroll.snap();
			}
		}
		float s = songScroll.get();
		dev.justaclient.render.LegacyImages.enableScissor(g, (int) songX, (int) songTop, (int) (songX + songW), (int) bottom);
		float artistX = songX + songW * 0.62f;
		for (int i = 0; i < rows.size(); i++) {
			float y = songTop + i * SONG_ROW - s;
			if (y + SONG_ROW < songTop || y > bottom) {
				continue;
			}
			Row row = rows.get(i);
			boolean now = current && row.index() == state.index() && state.hasTrack();
			boolean hot = mx >= songX && mx < songX + songW && my >= y && my < y + SONG_ROW && my >= songTop && my < bottom;
			if (now || hot) {
				Draw.rect(g, songX, y, songW, SONG_ROW - 1, 4f, Colors.fade(now ? Colors.withAlpha(tint, 0x40) : Theme.CONTROL_HOVER, a));
			}
			if (now) {
				playingMark(g, songX + 8, y + 4, tint, state.status() == HumState.Status.PLAYING, a);
			} else if (hot) {
				JacText.icon(g, Icons.PLAY, songX + 8, y + 5, 6f, Colors.fade(Theme.TEXT, a));
			} else {
				String number = Integer.toString(row.index() + 1);
				JacText.draw(g, number, songX + 17 - JacText.width(number, Theme.SMALL, JacText.Weight.REGULAR), y + 5, Colors.fade(Theme.TEXT_DIM, a * 0.8f),
					Theme.SMALL, JacText.Weight.REGULAR);
			}
			boolean hasArtist = !row.track().artist().isEmpty();
			float titleW = (hasArtist ? artistX - 8 : songX + songW - 8) - (songX + 24);
			JacText.draw(g, fit(row.track().title(), Theme.LABEL, JacText.Weight.SEMIBOLD, titleW), songX + 24, y + 4.5f,
				Colors.fade(now ? Colors.lerp(tint, 0xFFFFFFFF, 0.45f) : Theme.TEXT, a), Theme.LABEL, now ? JacText.Weight.SEMIBOLD : JacText.Weight.REGULAR);
			if (hasArtist) {
				JacText.draw(g, fit(row.track().artist(), Theme.SMALL + 0.5f, JacText.Weight.REGULAR, songX + songW - 8 - artistX), artistX, y + 5,
					Colors.fade(Theme.TEXT_DIM, a), Theme.SMALL + 0.5f, JacText.Weight.REGULAR);
			}
		}
		g.disableScissor();
		if (rows.isEmpty()) {
			String why = list == null ? "Loading..." : list.tracks().isEmpty() ? "No songs here. Put some in Hum's music folder, then press the refresh button."
				: "Nothing matches \"" + search.get().trim() + "\"";
			JacText.draw(g, why, songX + 2, songTop + 6, Colors.fade(Theme.TEXT_DIM, a), Theme.LABEL, JacText.Weight.REGULAR);
		}
	}

	/** Three bars that move while the song plays and rest while it is paused. */
	private static void playingMark(GuiGraphics g, float x, float y, int color, boolean moving, float a) {
		double t = System.nanoTime() / 1e9;
		for (int i = 0; i < 3; i++) {
			float h = moving ? 3f + 4f * (float) Math.abs(Math.sin(t * (3.1 + i * 0.9) + i * 1.7)) : 3f;
			Draw.rect(g, x + i * 3f, y + 8f - h, 2f, h, 1f, Colors.fade(color, a));
		}
	}

	private void bar(GuiGraphics g, @Nullable HumState state, int tint, int mx, int my, float a) {
		Draw.rect(g, barX, barY, barW, BAR_H, 7f, Colors.fade(Theme.CONTROL, a));
		boolean track = state != null && state.hasTrack();
		float ax = barX + 6;
		float ay = barY + 6;
		if (track && !shownCover.isEmpty() && coverTexture != null) {
			g.pose().pushPose();
			g.pose().translate(ax, ay, 0);
			g.pose().scale(ART / AlbumArt.COVER, ART / AlbumArt.COVER, 1);
			dev.justaclient.render.LegacyImages.blit(g, COVER, 0, 0, 0f, 0f, AlbumArt.COVER, AlbumArt.COVER, AlbumArt.COVER, AlbumArt.COVER,
				Colors.fade(0xFFFFFFFF, a));
			g.pose().popPose();
		} else {
			Draw.gradient(g, ax, ay, ART, ART, 5f, Colors.fade(Colors.lerp(tint, 0xFF000000, 0.15f), a), Colors.fade(Colors.lerp(tint, 0xFF000000, 0.45f), a),
				Colors.fade(Colors.lerp(tint, 0xFF000000, 0.7f), a), Colors.fade(Colors.lerp(tint, 0xFF000000, 0.4f), a));
			JacText.icon(g, Icons.MUSIC, ax + ART / 2f - 7f, ay + ART / 2f - 7f, 14f, Colors.fade(0xD0FFFFFF, a));
		}
		float tx = ax + ART + 7;
		float tw = infoW - ART - 18;
		String title = track ? state.title() : state == null ? "Hum" : state.count() == 0 ? "No music found" : "Stopped";
		String artist = track ? state.album().isBlank() || state.album().equals(state.artist()) ? state.artist()
			: state.artist().isBlank() ? state.album() : state.artist() + " · " + state.album() : state == null ? "Not running" : "Pick a song to play";
		JacText.draw(g, fit(title, Theme.LABEL + 1f, JacText.Weight.SEMIBOLD, tw), tx, barY + 11, Colors.fade(Theme.TEXT, a), Theme.LABEL + 1f,
			JacText.Weight.SEMIBOLD);
		JacText.draw(g, fit(artist, Theme.SMALL + 0.5f, JacText.Weight.REGULAR, tw), tx, barY + 23, Colors.fade(Theme.TEXT_DIM, a), Theme.SMALL + 0.5f,
			JacText.Weight.REGULAR);

		// Previous, play or pause, next.
		float cx = seekX + seekW / 2f;
		float cy = barY + 14f;
		boolean playing = state != null && state.status() == HumState.Status.PLAYING;
		int over = state == null ? -1 : transportHit(mx, my);
		JacText.icon(g, Icons.SKIP_BACK, cx - 30, cy - 4.5f, 9f, Colors.fade(over == 0 ? Theme.TEXT : Theme.TEXT_DIM, a));
		Draw.circle(g, cx, cy, 9.5f, Colors.fade(over == 1 ? Colors.lerp(tint, 0xFFFFFFFF, 0.2f) : tint, a));
		JacText.icon(g, playing ? Icons.PAUSE : Icons.PLAY, cx - (playing ? 4.5f : 3.6f), cy - 4.5f, 9f, Colors.fade(0xFFFFFFFF, a));
		JacText.icon(g, Icons.SKIP_FORWARD, cx + 21, cy - 4.5f, 9f, Colors.fade(over == 2 ? Theme.TEXT : Theme.TEXT_DIM, a));

		// Where the song is. Dragging shows where a release would take it.
		long duration = track ? state.durationMs() : 0;
		long position = track ? state.positionAt(System.nanoTime()) : 0;
		float part = duration > 0 ? Math.min(1f, position / (float) duration) : 0f;
		if (seeking) {
			part = seekAt;
			position = (long) (seekAt * duration);
		}
		float sy = barY + 34f;
		boolean overSeek = seeking || seekHit(mx, my);
		float thick = overSeek ? 4f : 3f;
		Draw.rect(g, seekX, sy - thick / 2f, seekW, thick, thick / 2f, Colors.fade(Theme.CONTROL_HOVER, a));
		if (part > 0f) {
			Draw.rect(g, seekX, sy - thick / 2f, Math.max(thick, seekW * part), thick, thick / 2f, Colors.fade(tint, a));
		}
		if (overSeek && duration > 0) {
			Draw.circle(g, seekX + seekW * part, sy, 3.5f, Colors.fade(Theme.KNOB, a));
		}
		String at = time(position);
		JacText.draw(g, at, seekX - 6 - JacText.width(at, Theme.SMALL, JacText.Weight.REGULAR), sy - 3, Colors.fade(Theme.TEXT_DIM, a), Theme.SMALL,
			JacText.Weight.REGULAR);
		JacText.draw(g, duration > 0 ? time(duration) : "-:--", seekX + seekW + 6, sy - 3, Colors.fade(Theme.TEXT_DIM, a), Theme.SMALL,
			JacText.Weight.REGULAR);

		// Shuffle and repeat.
		boolean shuffle = state != null && state.shuffle();
		String repeat = state == null ? "off" : state.repeat();
		float chipY = barY + 7f;
		float rightX = barX + barW - 8f;
		String repeatLabel = repeat.equals("one") ? "Repeat one" : repeat.equals("all") ? "Repeat all" : "Repeat off";
		float repeatW = JacText.width(repeatLabel, Theme.SMALL, JacText.Weight.SEMIBOLD) + 20f;
		float shuffleW = JacText.width("Shuffle", Theme.SMALL, JacText.Weight.SEMIBOLD) + 20f;
		chip(g, rightX - repeatW, chipY, repeatW, repeatLabel, Icons.REFRESH_CW, !repeat.equals("off"), tint, mx, my, a);
		chip(g, rightX - repeatW - 4 - shuffleW, chipY, shuffleW, "Shuffle", Icons.ARROW_LEFT_RIGHT, shuffle, tint, mx, my, a);

		// Volume. For a moment after a drag the place it was dragged to is shown, until Hum's own number catches up.
		int volume = state == null ? 0 : state.volume();
		if (settingVolume || System.currentTimeMillis() < volumeHeldUntil) {
			volume = volumeAt;
		}
		float vy = barY + 34f;
		boolean overVolume = settingVolume || volumeHit(mx, my);
		JacText.draw(g, "Vol", volumeX - 15, vy - 3, Colors.fade(Theme.TEXT_DIM, a), Theme.SMALL, JacText.Weight.REGULAR);
		Draw.rect(g, volumeX, vy - 1.5f, volumeW, 3f, 1.5f, Colors.fade(Theme.CONTROL_HOVER, a));
		if (volume > 0) {
			Draw.rect(g, volumeX, vy - 1.5f, Math.max(3f, volumeW * volume / 100f), 3f, 1.5f, Colors.fade(overVolume ? tint : Colors.lerp(tint, Theme.TEXT_DIM, 0.35f), a));
		}
		Draw.circle(g, volumeX + volumeW * volume / 100f, vy, overVolume ? 3.5f : 2.5f, Colors.fade(Theme.KNOB, a));
		String percent = volume + "%";
		JacText.draw(g, percent, rightX - JacText.width(percent, Theme.SMALL, JacText.Weight.REGULAR), vy - 3, Colors.fade(Theme.TEXT_DIM, a), Theme.SMALL,
			JacText.Weight.REGULAR);
	}

	private void chip(GuiGraphics g, float x, float y, float w, String label, Icons icon, boolean on, int tint, int mx, int my, float a) {
		boolean hot = mx >= x && mx < x + w && my >= y && my < y + 14;
		Draw.rect(g, x, y, w, 14, 7f, Colors.fade(on ? Colors.withAlpha(tint, hot ? 0x90 : 0x68) : hot ? Theme.CONTROL_HOVER : Theme.CONTROL, a));
		JacText.icon(g, icon, x + 6, y + 4, 6.5f, Colors.fade(on ? 0xFFFFFFFF : Theme.TEXT_DIM, a));
		JacText.draw(g, label, x + 15, y + 4, Colors.fade(on ? 0xFFFFFFFF : Theme.TEXT_DIM, a), Theme.SMALL, JacText.Weight.SEMIBOLD);
	}

	private void hint(GuiGraphics g, String text, int mx, int my, float a) {
		float w = JacText.width(text, Theme.SMALL + 0.5f, JacText.Weight.REGULAR) + 12;
		float x = Math.min(px + pw - PAD - w, mx - w / 2f);
		Draw.rect(g, x, my + 12, w, 14, 5f, Colors.fade(0xF0181A20, a));
		JacText.draw(g, text, x + 6, my + 16, Colors.fade(Theme.TEXT, a), Theme.SMALL + 0.5f, JacText.Weight.REGULAR);
	}

	// Where things are.

	private boolean closeHit(double mx, double my) {
		return mx >= px + pw - PAD - 14 && mx < px + pw - PAD && my >= py + 10 && my < py + 26;
	}

	private boolean rescanHit(double mx, double my) {
		return mx >= search.x - 20 && mx < search.x - 4 && my >= search.y && my < search.y + 16;
	}

	private boolean playAllHit(double mx, double my) {
		return mx >= songX + songW - 58 && mx < songX + songW && my >= top && my < top + 15;
	}

	/** 0 previous, 1 play or pause, 2 next, -1 none. */
	private int transportHit(double mx, double my) {
		float cx = seekX + seekW / 2f;
		float cy = barY + 14f;
		if (my < cy - 10 || my >= cy + 10) {
			return -1;
		}
		if (mx >= cx - 10 && mx < cx + 10) {
			return 1;
		}
		if (mx >= cx - 36 && mx < cx - 14) {
			return 0;
		}
		return mx >= cx + 14 && mx < cx + 36 ? 2 : -1;
	}

	private boolean seekHit(double mx, double my) {
		return mx >= seekX - 3 && mx < seekX + seekW + 3 && my >= barY + 28 && my < barY + 40;
	}

	private boolean volumeHit(double mx, double my) {
		return mx >= volumeX - 4 && mx < volumeX + volumeW + 4 && my >= barY + 28 && my < barY + 40;
	}

	private float along(double mx, float x, float w) {
		return (float) Math.max(0, Math.min(1, (mx - x) / w));
	}

	// Input.

	@Override
	protected boolean click(double mx, double my, int button, boolean doubleClick) {
		if (button != 0) {
			return false;
		}
		if (closeHit(mx, my)) {
			onClose();
			return true;
		}
		HumState state = link.state();
		if (state == null) {
			return false;
		}
		search.click(mx, my);
		if (rescanHit(mx, my)) {
			GuiSoundsFeature.menuClick();
			link.rescan();
			return true;
		}
		if (my >= barY) {
			return barClick(state, mx, my);
		}
		if (mx >= listX && mx < listX + listW && my >= top && my < bottom) {
			int i = (int) Math.floor((my - top - 3f + listScroll.get()) / LIST_ROW) - 1;
			List<HumLink.Playlist> lists = link.playlists();
			if (i < -1 || i >= lists.size()) {
				return true;
			}
			String name = i < 0 ? "" : lists.get(i).name();
			GuiSoundsFeature.menuClick();
			show(name);
			if (doubleClick || mx >= listX + listW - 22) {
				link.play(name);
			}
			return true;
		}
		HumLink.TrackList list = songs();
		if (list != null && playAllHit(mx, my) && !QUEUE.equals(viewing) && !list.tracks().isEmpty()) {
			GuiSoundsFeature.menuClick();
			link.play(list.name());
			return true;
		}
		if (list != null && mx >= songX && mx < songX + songW && my >= songTop && my < bottom) {
			List<Row> rows = rows(list);
			int i = (int) Math.floor((my - songTop + songScroll.get()) / SONG_ROW);
			if (i >= 0 && i < rows.size()) {
				GuiSoundsFeature.menuClick();
				if (list.queue()) {
					link.jump(rows.get(i).index());
				} else {
					link.pick(list.name(), rows.get(i).index());
				}
			}
			return true;
		}
		return false;
	}

	private boolean barClick(HumState state, double mx, double my) {
		int transport = transportHit(mx, my);
		if (transport >= 0) {
			GuiSoundsFeature.menuClick();
			switch (transport) {
				case 0 -> link.previous();
				case 1 -> link.toggle();
				default -> link.next();
			}
			return true;
		}
		if (seekHit(mx, my) && state.hasTrack() && state.durationMs() > 0) {
			seeking = true;
			seekAt = along(mx, seekX, seekW);
			return true;
		}
		if (volumeHit(mx, my)) {
			settingVolume = true;
			volumeAt = Math.round(along(mx, volumeX, volumeW) * 100f);
			link.volume(volumeAt);
			return true;
		}
		float chipY = barY + 7f;
		if (my >= chipY && my < chipY + 14) {
			float rightX = barX + barW - 8f;
			String repeat = state.repeat();
			String repeatLabel = repeat.equals("one") ? "Repeat one" : repeat.equals("all") ? "Repeat all" : "Repeat off";
			float repeatW = JacText.width(repeatLabel, Theme.SMALL, JacText.Weight.SEMIBOLD) + 20f;
			float shuffleW = JacText.width("Shuffle", Theme.SMALL, JacText.Weight.SEMIBOLD) + 20f;
			if (mx >= rightX - repeatW && mx < rightX) {
				GuiSoundsFeature.menuClick();
				link.cycleRepeat();
				return true;
			}
			if (mx >= rightX - repeatW - 4 - shuffleW && mx < rightX - repeatW - 4) {
				GuiSoundsFeature.menuClick();
				link.toggleShuffle();
				return true;
			}
		}
		return true;
	}

	@Override
	protected void drag(double mx, double my, int button) {
		if (seeking) {
			seekAt = along(mx, seekX, seekW);
		} else if (settingVolume) {
			int next = Math.round(along(mx, volumeX, volumeW) * 100f);
			if (next != volumeAt) {
				volumeAt = next;
				link.volume(next);
			}
		}
	}

	@Override
	protected void release(double mx, double my, int button) {
		HumState state = link.state();
		if (seeking && state != null && state.durationMs() > 0) {
			link.seek((long) (seekAt * state.durationMs()));
		}
		if (settingVolume) {
			volumeHeldUntil = System.currentTimeMillis() + 400;
		}
		seeking = false;
		settingVolume = false;
	}

	@Override
	protected boolean scroll(double mx, double my, double amount) {
		if (volumeHit(mx, my) || mx >= barX + barW - sideW && my >= barY) {
			// The wheel over the volume turns it, five at a time.
			HumState state = link.state();
			if (state != null) {
				volumeAt = Math.max(0, Math.min(100, (System.currentTimeMillis() < volumeHeldUntil ? volumeAt : state.volume()) + (amount > 0 ? 5 : -5)));
				volumeHeldUntil = System.currentTimeMillis() + 400;
				link.volume(volumeAt);
			}
			return true;
		}
		if (mx < songX) {
			listScroll.scroll(amount, LIST_ROW * 2);
		} else {
			songScroll.scroll(amount, SONG_ROW * 3);
		}
		return true;
	}

	@Override
	protected boolean key(int key, boolean ctrl, boolean shift) {
		if (search.focused && search.key(key, ctrl)) {
			songScroll.scrollTo(0);
			return true;
		}
		if (search.focused || !link.connected()) {
			return false;
		}
		switch (key) {
			case InputConstants.KEY_SPACE -> link.toggle();
			case InputConstants.KEY_RIGHT -> link.next();
			case InputConstants.KEY_LEFT -> link.previous();
			default -> {
				return false;
			}
		}
		return true;
	}

	@Override
	protected boolean typed(String text) {
		if (!link.connected() || !search.focused && text.isBlank()) {
			// Space is play and pause unless a search is being typed.
			return true;
		}
		search.focused = true;
		search.typed(text);
		songScroll.scrollTo(0);
		return true;
	}
}
