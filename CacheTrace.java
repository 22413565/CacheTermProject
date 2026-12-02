import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class CacheTrace {
    private static final String TRACE_HEADER =
            "step,address,set,result,way0,way1,way2,way3,evicted,cumulative_misses";
    private static final int MAX_STEPS = 10_000;

    enum Policy {
        LRU("LRU", "lru"), FIFO("FIFO", "fifo"), RANDOM("Random", "random"),
        EVICTED_COUNT("Evicted Count", "evicted-count");

        final String label;
        final String argument;

        Policy(String label, String argument) {
            this.label = label;
            this.argument = argument;
        }

        @Override public String toString() { return label; }
    }

    record Summary(Policy policy, long hits, long misses) {
        double missPercent() { return 100.0 * misses / (hits + misses); }
    }

    record Run(List<String[]> steps, List<Summary> summaries) {}

    private final Path executable;

    CacheTrace(Path executable) {
        this.executable = executable.toAbsolutePath();
    }

    Run simulate(Policy selected, long seed, String input) throws IOException, InterruptedException {
        List<String> addresses = parseAddresses(input);
        if (!Files.isRegularFile(executable)) {
            throw new IOException("C 실행 파일을 찾을 수 없습니다.\n" + executable);
        }

        Path traceInput = Files.createTempFile("cache-addresses-", ".txt");
        try {
            Files.write(traceInput, addresses, StandardCharsets.US_ASCII);
            Path traceOutput = Files.createTempFile("cache-result-", ".csv");
            try {
                List<String[]> steps = readSteps(execute(selected, seed, false, traceInput, traceOutput),
                        addresses.size());
                long misses = Long.parseLong(steps.get(steps.size() - 1)[9]);
                List<Summary> summaries = new ArrayList<>();
                for (Policy policy : Policy.values()) {
                    if (policy == selected) {
                        summaries.add(new Summary(policy, addresses.size() - misses, misses));
                    } else {
                        summaries.add(readSummary(policy, execute(policy, seed, true, traceInput, traceOutput),
                                addresses.size()));
                    }
                }
                return new Run(List.copyOf(steps), List.copyOf(summaries));
            } finally {
                Files.deleteIfExists(traceOutput);
            }
        } finally {
            Files.deleteIfExists(traceInput);
        }
    }

    private List<String> execute(Policy policy, long seed, boolean summary, Path input, Path output)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(executable.toString(), policy.argument, Long.toString(seed)));
        if (summary) command.add("--summary");
        Process process = new ProcessBuilder(command).redirectInput(input.toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                throw new IOException(policy + " 실행 제한 시간을 초과했습니다.");
            }
            List<String> lines = Files.readAllLines(output, StandardCharsets.UTF_8);
            if (process.exitValue() != 0) {
                throw new IOException(policy + " 실행 실패: " +
                        (lines.isEmpty() ? process.exitValue() : lines.get(lines.size() - 1)));
            }
            return lines;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor();
            }
        }
    }

    private static List<String> parseAddresses(String input) {
        String trimmed = input.replace(',', ' ').strip();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("접근 주소를 한 개 이상 입력하세요.");
        String[] tokens = trimmed.split("(?U)\\s+");
        if (tokens.length > MAX_STEPS) throw new IllegalArgumentException("주소는 최대 10,000개까지 입력할 수 있습니다.");
        List<String> addresses = new ArrayList<>(tokens.length);
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i];
            boolean hex = token.startsWith("0x") || token.startsWith("0X");
            String digits = hex ? token.substring(2) : token;
            try {
                if (!digits.matches(hex ? "[0-9a-fA-F]+" : "[0-9]+")) throw new NumberFormatException();
                long address = Long.parseUnsignedLong(digits, hex ? 16 : 10);
                addresses.add("0x" + Long.toUnsignedString(address, 16));
            } catch (NumberFormatException invalid) {
                String preview = token.length() > 48 ? token.substring(0, 48) + "…" : token;
                throw new IllegalArgumentException((i + 1) + "번째 주소가 올바르지 않습니다. " + preview);
            }
        }
        return addresses;
    }

    private static List<String[]> readSteps(List<String> lines, int count) throws IOException {
        if (lines.size() != count + 1 || !TRACE_HEADER.equals(lines.get(0))) {
            throw new IOException("단계별 CSV의 헤더 또는 행 수가 올바르지 않습니다.");
        }
        List<String[]> steps = new ArrayList<>(count);
        int misses = 0;
        for (int i = 1; i < lines.size(); i++) {
            String[] row = lines.get(i).split(",", -1);
            if (row.length != 10 || !row[0].equals(Integer.toString(i)) ||
                    !(row[3].equals("HIT") || row[3].equals("MISS"))) {
                throw new IOException("잘못된 단계별 CSV 행: " + i);
            }
            if (row[3].equals("MISS")) misses++;
            if (!row[9].equals(Integer.toString(misses))) {
                throw new IOException("누적 미스가 일치하지 않습니다. 단계 " + i);
            }
            steps.add(row);
        }
        return steps;
    }

    private static Summary readSummary(Policy policy, List<String> lines, int count) throws IOException {
        if (lines.size() == 2 && lines.get(0).equals("hits,misses")) {
            String[] values = lines.get(1).split(",", -1);
            try {
                if (values.length == 2) {
                    long hits = Long.parseLong(values[0]);
                    long misses = Long.parseLong(values[1]);
                    if (hits >= 0 && hits <= count && misses == count - hits) return new Summary(policy, hits, misses);
                }
            } catch (NumberFormatException invalid) {
                throw new IOException(policy + " 비교 CSV에 잘못된 숫자가 있습니다.", invalid);
            }
        }
        throw new IOException(policy + " 비교 CSV의 헤더 또는 접근 횟수가 올바르지 않습니다.");
    }
}
