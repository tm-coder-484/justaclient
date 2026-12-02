package dev.justaclient.common.hum;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/**
 * A direct line to Hum, the background music player. Hum answers on a named pipe on this computer, so a button press
 * is acted on and answered within a millisecond or two, where going through Windows' media controls takes the best
 * part of a second; it is also the only way to see Hum's playlists and pick a song.
 *
 * <p>One background thread owns the pipe. It carries out what is asked in order, and in between asks Hum how things
 * stand a few times a second. Everything it learns is kept in fields any thread can read, so drawing never waits.
 * While nobody has called {@link #retain} there is no thread and nothing is opened. Plain Java, shared by every
 * Minecraft version.
 */
public final class HumLink {
	/** Carries one request to Hum and brings back the answer. */
	public interface Transport {
		String ask(String request) throws IOException;

		void close();
	}

	/** Opens a {@link Transport}; fails when Hum is not running. */
	public interface Connector {
		Transport open() throws IOException;
	}

	/** A playlist: a folder inside Hum's music folder, or an .m3u file. {@code top} is false for a folder inside a folder. */
	public record Playlist(String name, int count, boolean top) {
		/** The last part of the name: {@code Live} for {@code Rock/Live}. */
		public String shortName() {
			return name.substring(name.lastIndexOf('/') + 1);
		}

		/** How many folders deep it is: 0 for {@code Rock}, 1 for {@code Rock/Live}. */
		public int depth() {
			return top ? 0 : (int) name.chars().filter(c -> c == '/').count();
		}
	}

	public record Track(String title, String artist) {
	}

	/**
	 * The songs of one list. {@code name} is the playlist (empty for all the songs); {@code queue} marks the list Hum is
	 * playing through when that is neither, such as a folder handed to it to play once.
	 */
	public record TrackList(String name, boolean queue, long library, List<Track> tracks) {
	}

	/** The playing song's picture as the JPEG or PNG file it is. */
	public record Cover(String id, byte[] image) {
	}

	public static final String PIPE = "\\\\.\\pipe\\hum-control";
	/** How often to look for Hum while it is not running. Looking costs next to nothing. */
	private static final long RETRY_MS = 2000L;
	private static final int DEFAULT_POLL_MS = 250;

	private static @Nullable HumLink system;

	private final Connector connector;
	private final LinkedBlockingQueue<String> jobs = new LinkedBlockingQueue<>();
	private volatile @Nullable HumState state;
	private volatile List<Playlist> playlists = List.of();
	private volatile int allCount;
	private volatile @Nullable TrackList tracks;
	private volatile @Nullable Cover cover;
	private volatile @Nullable String wantName;
	private volatile boolean wantQueue;
	private volatile boolean wantLists;
	private volatile int pollMs = DEFAULT_POLL_MS;
	private volatile Runnable onChange = () -> {
	};
	private volatile int generation;
	private int users;
	private @Nullable Thread worker;
	// Only the worker thread touches these.
	private long listsLibrary = -1;
	private String coverId = "";

	public HumLink(Connector connector) {
		this.connector = connector;
	}

	/**
	 * The link to the Hum on this computer. Hum is a Windows program, so elsewhere this never connects.
	 * {@code -Djustaclient.humDemo=true} connects to a pretend Hum instead, for looking at the screens without one.
	 */
	public static synchronized HumLink system() {
		if (system == null) {
			if (Boolean.getBoolean("justaclient.humDemo")) {
				HumDemo demo = new HumDemo();
				system = new HumLink(() -> demo);
			} else if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
				system = new HumLink(() -> new HumPipe(PIPE));
			} else {
				system = new HumLink(() -> {
					throw new IOException("Hum runs on Windows");
				});
			}
		}
		return system;
	}

	/** Starts the link if this is its first user. Every call is to be matched by one {@link #release}. */
	public synchronized void retain() {
		if (users++ > 0) {
			return;
		}
		int gen = ++generation;
		Thread thread = new Thread(() -> run(gen), "Justaclient Hum link");
		thread.setDaemon(true);
		worker = thread;
		thread.start();
	}

	/** Stops the link once its last user lets go. */
	public synchronized void release() {
		if (users == 0 || --users > 0) {
			return;
		}
		generation++;
		Thread thread = worker;
		worker = null;
		if (thread != null) {
			thread.interrupt();
		}
	}

	/** Called (from the link's thread) when what Hum is doing changes, and after everything asked of it. */
	public void onChange(Runnable listener) {
		onChange = listener;
	}

	// What is known. All of it may be read from any thread.

	/** What Hum is doing, or null while Hum is not running. */
	public @Nullable HumState state() {
		return state;
	}

	public boolean connected() {
		return state != null;
	}

	public List<Playlist> playlists() {
		return playlists;
	}

	/** How many songs Hum has altogether. */
	public int allCount() {
		return allCount;
	}

	/** The songs last asked for with {@link #view} or {@link #viewQueue}, once they have arrived. */
	public @Nullable TrackList tracks() {
		return tracks;
	}

	public @Nullable Cover cover() {
		return cover;
	}

	// What can be asked.

	/** Keeps the list of playlists up to date. Only a screen that shows them needs it. */
	public void wantPlaylists(boolean want) {
		wantLists = want;
		wake();
	}

	/** Asks for the songs of a playlist; an empty name is all the songs. */
	public void view(String name) {
		wantQueue = false;
		wantName = name;
		wake();
	}

	/** Asks for the songs of whatever list Hum is playing through. */
	public void viewQueue() {
		wantQueue = true;
		wantName = "";
		wake();
	}

	/** Stops keeping a song list up to date. */
	public void viewNothing() {
		wantName = null;
	}

	/** How often to ask Hum how things stand: more often while its screen is open. */
	public void pollEvery(int millis) {
		pollMs = Math.max(50, millis);
		wake();
	}

	public void toggle() {
		send("toggle");
	}

	public void next() {
		send("next");
	}

	public void previous() {
		send("prev");
	}

	public void seek(long positionMs) {
		latest("seek ", Long.toString(Math.max(0, positionMs)));
	}

	public void volume(int percent) {
		latest("volume ", Integer.toString(Math.max(0, Math.min(100, percent))));
	}

	public void toggleShuffle() {
		send("shuffle toggle");
	}

	public void cycleRepeat() {
		send("repeat cycle");
	}

	/** Plays a playlist from its start; an empty name is all the songs. */
	public void play(String playlist) {
		send(playlist.isEmpty() ? "playlist" : "playlist " + oneLine(playlist));
	}

	/** Plays song {@code index} (from 0) of a playlist; an empty name is all the songs. */
	public void pick(String playlist, int index) {
		send(playlist.isEmpty() ? "pick " + index : "pick " + index + " " + oneLine(playlist));
	}

	/** Plays song {@code index} of the list Hum is playing through. */
	public void jump(int index) {
		send("jump " + index);
	}

	/** Has Hum read its music folders again. */
	public void rescan() {
		send("rescan");
	}

	/** Sends a request line as it is. The answer, if it is a state, becomes {@link #state}. */
	public void send(String request) {
		jobs.offer(request);
	}

	/** Sends a request that replaces any of its kind still waiting: only the last place a slider was dragged to matters. */
	private void latest(String word, String value) {
		jobs.removeIf(job -> job.startsWith(word));
		jobs.offer(word + value);
	}

	private void wake() {
		jobs.offer("state");
	}

	private static String oneLine(String text) {
		return text.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
	}

	// The worker.

	private void run(int gen) {
		Transport transport = null;
		long retryAt = 0L;
		String pending = null;
		try {
			while (gen == generation) {
				if (transport == null) {
					long wait = retryAt - System.currentTimeMillis();
					if (wait > 0 && pending == null) {
						// Hum is not there. Something asked for now is worth looking again at once.
						pending = jobs.poll(wait, TimeUnit.MILLISECONDS);
						if (pending == null) {
							continue;
						}
					}
					try {
						transport = connector.open();
					} catch (IOException | RuntimeException e) {
						retryAt = System.currentTimeMillis() + RETRY_MS;
						pending = null;
						jobs.clear();
						lost();
						continue;
					}
				}
				String request = pending != null ? pending : jobs.poll(pollMs, TimeUnit.MILLISECONDS);
				pending = null;
				try {
					HumReply reply = HumReply.parse(transport.ask(request == null ? "state" : request));
					if (reply.ok() && reply.has("status")) {
						accept(reply, request != null && !request.equals("state"));
					}
					followUp(transport);
				} catch (IOException | RuntimeException e) {
					transport.close();
					transport = null;
					retryAt = System.currentTimeMillis() + RETRY_MS;
					lost();
				}
			}
		} catch (InterruptedException e) {
			// Released.
		} finally {
			if (transport != null) {
				transport.close();
			}
			lost();
		}
	}

	private void lost() {
		boolean was = state != null;
		state = null;
		cover = null;
		coverId = "";
		listsLibrary = -1;
		tracks = null;
		if (was) {
			onChange.run();
		}
	}

	private void accept(HumReply reply, boolean commanded) {
		HumState next = HumState.from(reply, System.nanoTime());
		HumState before = state;
		state = next;
		boolean changed = commanded || before == null || before.status() != next.status() || !before.trackKey().equals(next.trackKey())
			|| before.durationMs() != next.durationMs() || before.volume() != next.volume() || before.shuffle() != next.shuffle()
			|| !before.repeat().equals(next.repeat()) || !before.scope().equals(next.scope()) || !before.playlist().equals(next.playlist())
			|| before.index() != next.index() || Math.abs(before.positionAt(next.sampledAt()) - next.positionMs()) > 300;
		if (changed) {
			onChange.run();
		}
	}

	/** Fetches what the state says is out of date: the picture, the playlists, the songs being looked at. */
	private void followUp(Transport transport) throws IOException {
		HumState now = state;
		if (now == null) {
			return;
		}
		if (!now.cover().equals(coverId)) {
			Cover fetched = null;
			if (now.hasCover()) {
				HumReply reply = HumReply.parse(transport.ask("cover"));
				String data = reply.get("data");
				if (reply.ok() && !data.isEmpty()) {
					try {
						fetched = new Cover(now.cover(), Base64.getDecoder().decode(data));
					} catch (IllegalArgumentException e) {
						// Not a picture after all.
					}
				}
			}
			coverId = now.cover();
			cover = fetched;
			onChange.run();
		}
		if (wantLists && listsLibrary != now.library()) {
			HumReply reply = HumReply.parse(transport.ask("playlists"));
			if (reply.ok()) {
				List<Playlist> lists = new ArrayList<>();
				for (String entry : reply.all("list")) {
					String[] parts = entry.split(String.valueOf(HumReply.UNIT), -1);
					if (parts.length >= 3) {
						lists.add(new Playlist(parts[0], number(parts[1]), !parts[2].equals("0")));
					}
				}
				allCount = (int) reply.number("all");
				playlists = List.copyOf(lists);
				listsLibrary = now.library();
			}
		}
		String want = wantName;
		boolean queue = wantQueue;
		if (want == null) {
			return;
		}
		TrackList have = tracks;
		boolean fresh = have != null && have.queue() == queue && have.library() == now.library()
			&& (queue ? have.tracks().size() == now.count() : have.name().equalsIgnoreCase(want));
		if (fresh) {
			return;
		}
		HumReply reply = HumReply.parse(transport.ask(queue ? "queue" : want.isEmpty() ? "tracks" : "tracks " + oneLine(want)));
		List<Track> songs = new ArrayList<>();
		for (String entry : reply.all("t")) {
			int cut = entry.indexOf(HumReply.UNIT);
			songs.add(cut < 0 ? new Track(entry, "") : new Track(entry.substring(0, cut), entry.substring(cut + 1)));
		}
		// A playlist that is gone comes back as an error: an empty list under the name asked for, so it is not asked again.
		tracks = new TrackList(queue || !reply.ok() ? want : reply.get("name"), queue, now.library(), List.copyOf(songs));
	}

	private static int number(String text) {
		try {
			return Integer.parseInt(text);
		} catch (NumberFormatException e) {
			return 0;
		}
	}
}
