package dev.justaclient.common.hum;

/**
 * What Hum is doing: the song, where it is in it, and the list it is playing through. {@code sampledAt} is the
 * {@link System#nanoTime} of the reading, so the position can be moved on smoothly between readings.
 *
 * @param scope    {@code all} (every song), {@code playlist} or {@code files} (something handed over to play once)
 * @param playlist the playlist's name when {@code scope} is {@code playlist}
 * @param index    the song's number in that list, from 0
 * @param count    how many songs the list has
 * @param cover    names the song's picture; {@code 0} when it has none
 * @param library  goes up whenever Hum reads its music folders again
 */
public record HumState(Status status, String title, String artist, String album, long positionMs, long durationMs, int volume, boolean shuffle,
	String repeat, String scope, String playlist, int index, int count, String cover, long library, long sampledAt) {

	public enum Status {
		PLAYING,
		PAUSED,
		STOPPED
	}

	public static HumState from(HumReply reply, long nanoTime) {
		Status status = switch (reply.get("status")) {
			case "playing" -> Status.PLAYING;
			case "paused" -> Status.PAUSED;
			default -> Status.STOPPED;
		};
		String cover = reply.get("cover");
		return new HumState(status, reply.get("title"), reply.get("artist"), reply.get("album"), reply.number("position"), reply.number("duration"),
			(int) reply.number("volume"), reply.get("shuffle").equals("on"), reply.get("repeat"), reply.get("scope"), reply.get("playlist"),
			(int) reply.number("index"), (int) reply.number("count"), cover.isEmpty() ? "0" : cover, reply.number("library"), nanoTime);
	}

	public boolean hasTrack() {
		return status != Status.STOPPED && !title.isEmpty();
	}

	public boolean hasCover() {
		return !cover.equals("0");
	}

	/** The position at {@code nanoTime}, moved on from the reading while playing. */
	public long positionAt(long nanoTime) {
		long position = positionMs;
		if (status == Status.PLAYING) {
			position += (nanoTime - sampledAt) / 1_000_000L;
		}
		return durationMs > 0 ? Math.max(0, Math.min(durationMs, position)) : Math.max(0, position);
	}

	/** Whether {@code name} (empty for all the songs) is the list being played. */
	public boolean playing(String name) {
		return name.isEmpty() ? scope.equals("all") : scope.equals("playlist") && playlist.equals(name);
	}

	/** Identifies the song, to notice when it changes. */
	public String trackKey() {
		return title + '\u0000' + artist + '\u0000' + album;
	}
}
