package dev.justaclient.media;

import dev.justaclient.Justaclient;
import dev.justaclient.common.hum.HumLink;
import dev.justaclient.common.hum.HumState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/**
 * Hum, the background music player, read and commanded over its own direct line whenever it is running, with the
 * computer's usual source underneath for everything else. Through the line a media key is acted on and its result is
 * back within a few milliseconds, where the round trip through Windows' media controls takes most of a second, and the
 * card shows Hum whatever "Spotify only" says.
 *
 * <p>While Hum plays, the usual source is not asked at all, and on Windows its PowerShell helper is shut down after a
 * moment: Hum is then the only thing running for the music.
 */
final class HumSource implements MediaSource {
	/** The usual source is consulted once Hum has not been playing for this long: a pause and play in between costs nothing. */
	private static final long OTHER_AFTER_MS = 10_000L;
	/** The usual source is shut down once Hum has been playing for this long. */
	private static final long CLOSE_OTHER_AFTER_MS = 15_000L;
	private static final int COVER_SLOTS = 4;

	private final MediaSource other;
	private final HumLink link = HumLink.system();
	private boolean fromHum;
	private boolean otherOpen;
	private long humPlayingSince;
	private long humLastPlayed;
	private @Nullable Path coverDir;
	private String coverId = "";
	private @Nullable String coverPath;
	private int coverSlot;

	HumSource(MediaSource other) {
		this.other = other;
		link.retain();
	}

	@Override
	public void onChange(Runnable listener) {
		link.onChange(listener);
		other.onChange(listener);
	}

	@Override
	public MediaState poll() {
		HumState hum = link.state();
		long now = System.currentTimeMillis();
		if (hum != null && hum.status() == HumState.Status.PLAYING) {
			if (humPlayingSince == 0L) {
				humPlayingSince = now;
			}
			humLastPlayed = now;
			if (otherOpen && now - humPlayingSince > CLOSE_OTHER_AFTER_MS) {
				other.close();
				otherOpen = false;
			}
			return fromHum(hum);
		}
		humPlayingSince = 0L;
		boolean humLoaded = hum != null && hum.hasTrack();
		if (humLoaded && !otherOpen && now - humLastPlayed < OTHER_AFTER_MS) {
			return fromHum(hum);
		}
		MediaState seen = other.poll();
		otherOpen = true;
		if (humLoaded && seen.status() != MediaState.Status.PLAYING) {
			return fromHum(hum);
		}
		fromHum = false;
		return seen;
	}

	private MediaState fromHum(HumState hum) {
		fromHum = true;
		MediaState.Status status = hum.status() == HumState.Status.PLAYING ? MediaState.Status.PLAYING : MediaState.Status.PAUSED;
		return new MediaState(status, hum.title(), hum.artist(), hum.album(), hum.positionMs(), hum.durationMs(), cover(hum), "Hum", hum.sampledAt());
	}

	/** The song's picture as a file the cover loader can read, once the link has fetched it. */
	private @Nullable String cover(HumState hum) {
		if (!hum.hasCover()) {
			return null;
		}
		if (hum.cover().equals(coverId)) {
			return coverPath;
		}
		HumLink.Cover cover = link.cover();
		if (cover == null || !cover.id().equals(hum.cover())) {
			// Still on its way; the last song's picture must not stand in for it.
			return null;
		}
		try {
			if (coverDir == null) {
				coverDir = Files.createTempDirectory("justaclient-hum");
				coverDir.toFile().deleteOnExit();
				for (int i = 0; i < COVER_SLOTS; i++) {
					coverDir.resolve("cover" + i + ".img").toFile().deleteOnExit();
				}
			}
			// A new file name for each song, so the card sees that the cover changed.
			coverSlot = (coverSlot + 1) % COVER_SLOTS;
			Path file = coverDir.resolve("cover" + coverSlot + ".img");
			Files.write(file, cover.image());
			coverPath = file.toString();
		} catch (IOException e) {
			Justaclient.LOGGER.debug("Could not save Hum's cover", e);
			coverPath = null;
		}
		coverId = hum.cover();
		return coverPath;
	}

	@Override
	public void send(Command command) {
		if (!fromHum) {
			other.send(command);
			return;
		}
		switch (command) {
			case TOGGLE -> link.toggle();
			case NEXT -> link.next();
			case PREVIOUS -> link.previous();
		}
	}

	@Override
	public void close() {
		link.onChange(() -> {
		});
		link.release();
		other.close();
	}
}
