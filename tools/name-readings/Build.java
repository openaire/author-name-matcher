import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import java.util.zip.GZIPOutputStream;
import net.sourceforge.pinyin4j.PinyinHelper;

/** Writes the compact dictionaries the library loads, from the prototype's. */
public class Build {
	public static void main(String[] a) throws Exception {
		final Readings r = new Readings(Paths.get(a[0]));
		final Path out = Paths.get(a[1]);
		Files.createDirectories(out);
		write(out.resolve("zh-surnames.tsv.gz"), r.zhSurname);
		write(out.resolve("ja-surnames.tsv.gz"), r.jaSurname);
		write(out.resolve("ja-given.tsv.gz"), r.jaGiven);
		write(out.resolve("ko-surnames.tsv.gz"), r.koSurname);
		final Map<String, Set<String>> ar = new TreeMap<>();
		for (String k : r.arWord.keySet()) {
			final List<String> w = r.aligned(k);
			if (!w.isEmpty())
				ar.put(k, new LinkedHashSet<>(w));
		}
		write(out.resolve("ar-words.tsv.gz"), ar);
		final Map<String, Set<String>> yue = new TreeMap<>();
		r.jyutping.forEach((c, j) -> yue.put(String.valueOf(c), new LinkedHashSet<>(List.of(j))));
		write(out.resolve("zh-cantonese.tsv.gz"), yue);
		// pinyin syllable -> Wade-Giles, over every character pinyin4j knows
		final Map<String, Set<String>> wg = new TreeMap<>();
		for (char c = 0x4E00; c <= 0x9FFF; c++) {
			final String[] hy = PinyinHelper.toHanyuPinyinStringArray(c);
			final String[] w = PinyinHelper.toWadeGilesPinyinStringArray(c);
			if (hy == null || w == null)
				continue;
			for (int i = 0; i < hy.length && i < w.length; i++)
				if (hy[i] != null && w[i] != null)
				wg.computeIfAbsent(hy[i].replaceAll("\\d", "").replace("u:", "v"), k -> new TreeSet<>())
					.add(w[i].replaceAll("[\\d'’`]", "").replace("u:", "u").toLowerCase());
		}
		write(out.resolve("zh-wade-giles.tsv.gz"), wg);
	}

	static void write(Path p, Map<String, Set<String>> m) throws IOException {
		try (Writer w = new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(p)), StandardCharsets.UTF_8)) {
			for (Map.Entry<String, Set<String>> e : new TreeMap<>(m).entrySet())
				if (!e.getValue().isEmpty())
					w.write(e.getKey() + "\t" + String.join(",", e.getValue()) + "\n");
		}
		System.out.println(p.getFileName() + " " + m.size() + " entries, " + Files.size(p) / 1024 + " KB");
	}
}
