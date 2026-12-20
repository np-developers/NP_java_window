package com.npjava.core.completion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The JDK classes used for suggestions and imports. Starts with a curated list of the commonly used classes (so the
 * suggestions work immediately) and is replaced by the complete public API of the selected JDK once
 * {@link JdkIndex} has read it (see {@link #install}). Curated classes always win when two packages have a class of
 * the same name (java.util.Date before java.sql.Date); the others are offered as alternatives.
 */
final class JdkClasses {

    private static final String[][] TABLE = {
        {"java.lang", "Object String StringBuilder StringBuffer Math StrictMath System Integer Long Double Float Short Byte "
                + "Character Boolean Number Void Thread Runnable Runtime Process ProcessBuilder Exception RuntimeException Error "
                + "Throwable StackOverflowError OutOfMemoryError AssertionError ArithmeticException ArrayIndexOutOfBoundsException "
                + "IndexOutOfBoundsException StringIndexOutOfBoundsException NullPointerException NumberFormatException "
                + "ClassCastException IllegalArgumentException IllegalStateException UnsupportedOperationException "
                + "InterruptedException CloneNotSupportedException ClassNotFoundException ArrayStoreException "
                + "NegativeArraySizeException SecurityException Iterable Comparable CharSequence AutoCloseable Cloneable Enum "
                + "Record Class ClassLoader StackTraceElement ThreadLocal Override Deprecated SuppressWarnings "
                + "FunctionalInterface SafeVarargs"},
        {"java.util", "Scanner List ArrayList LinkedList Map HashMap LinkedHashMap TreeMap Set HashSet LinkedHashSet TreeSet "
                + "Queue Deque ArrayDeque PriorityQueue Stack Vector Hashtable Collection Collections Arrays Objects Optional "
                + "OptionalInt OptionalDouble OptionalLong Random Iterator ListIterator Comparator Date Calendar "
                + "GregorianCalendar TimeZone Locale UUID StringTokenizer StringJoiner BitSet Properties Timer TimerTask "
                + "EnumMap EnumSet NoSuchElementException InputMismatchException ConcurrentModificationException Formatter "
                + "Base64 IntSummaryStatistics DoubleSummaryStatistics SortedMap SortedSet NavigableMap NavigableSet "
                + "AbstractList AbstractMap Currency SplittableRandom"},
        {"java.util.function", "Function BiFunction Supplier Consumer BiConsumer Predicate BiPredicate UnaryOperator "
                + "BinaryOperator IntFunction IntPredicate IntUnaryOperator IntBinaryOperator ToIntFunction ToDoubleFunction "
                + "ToLongFunction IntConsumer IntSupplier BooleanSupplier DoubleFunction DoubleUnaryOperator "
                + "DoubleBinaryOperator LongFunction"},
        {"java.util.stream", "Stream IntStream LongStream DoubleStream Collectors Collector StreamSupport"},
        {"java.util.concurrent", "ExecutorService Executors Executor Future CompletableFuture Callable ConcurrentHashMap "
                + "CopyOnWriteArrayList CountDownLatch CyclicBarrier Semaphore TimeUnit ThreadLocalRandom BlockingQueue "
                + "LinkedBlockingQueue ArrayBlockingQueue ScheduledExecutorService ExecutionException TimeoutException "
                + "ForkJoinPool ConcurrentLinkedQueue"},
        {"java.util.concurrent.atomic", "AtomicInteger AtomicLong AtomicBoolean AtomicReference"},
        {"java.util.concurrent.locks", "Lock ReentrantLock ReadWriteLock ReentrantReadWriteLock Condition"},
        {"java.util.regex", "Pattern Matcher PatternSyntaxException"},
        {"java.io", "File FileReader FileWriter FileInputStream FileOutputStream BufferedReader BufferedWriter "
                + "InputStreamReader OutputStreamWriter InputStream OutputStream PrintStream PrintWriter Reader Writer "
                + "IOException FileNotFoundException UncheckedIOException Serializable ObjectInputStream ObjectOutputStream "
                + "ByteArrayInputStream ByteArrayOutputStream DataInputStream DataOutputStream BufferedInputStream "
                + "BufferedOutputStream StringReader StringWriter Closeable Console EOFException"},
        {"java.nio.file", "Files Path Paths StandardOpenOption StandardCopyOption NoSuchFileException DirectoryStream "
                + "FileVisitResult SimpleFileVisitor"},
        {"java.nio.charset", "StandardCharsets Charset"},
        {"java.math", "BigInteger BigDecimal RoundingMode MathContext"},
        {"java.text", "DecimalFormat SimpleDateFormat NumberFormat DateFormat ParseException MessageFormat"},
        {"java.time", "LocalDate LocalDateTime LocalTime Instant Duration Period ZonedDateTime ZoneId DayOfWeek Month Year "
                + "YearMonth Clock OffsetDateTime"},
        {"java.time.format", "DateTimeFormatter DateTimeParseException"},
        {"java.time.temporal", "ChronoUnit"},
        {"java.net", "URL URI Socket ServerSocket HttpURLConnection InetAddress URLEncoder URLDecoder "
                + "MalformedURLException URISyntaxException"},
        {"java.net.http", "HttpClient HttpRequest HttpResponse"},
        {"java.lang.reflect", "Method Field Constructor Modifier InvocationTargetException"},
    };

    /** One consistent view of everything; swapped as a whole, so readers never see a half-built index. */
    record Snapshot(Map<String, String> simpleToFqn, Map<String, List<String>> alternatives, List<String> packages,
                    List<String> allFqns, Map<String, String> kinds, java.util.Set<String> curated) {}

    private static final List<String> PACKAGE_PRIORITY = List.of("java.lang", "java.util", "java.io", "java.nio.file",
            "java.time", "java.math", "java.net", "java.text", "java.util.function", "java.util.stream",
            "java.util.concurrent", "java.nio", "java.sql", "javax.swing", "java.awt");

    private static volatile Snapshot snapshot = build(List.of());

    private JdkClasses() {}

    static Snapshot get() {
        return snapshot;
    }

    static Map<String, String> simpleToFqn() {
        return snapshot.simpleToFqn();
    }

    static String packageOf(String fqn) {
        return fqn.substring(0, fqn.lastIndexOf('.'));
    }

    /** "class", "interface", "enum" or "@interface" (annotation); "class" if unknown. */
    static String kindOf(String fqn) {
        return snapshot.kinds().getOrDefault(fqn, "class");
    }

    /** Replaces the curated list by the full API of a JDK (the curated classes keep their precedence). */
    static void install(List<JdkIndex.Entry> entries) {
        snapshot = build(entries);
    }

    private static int priority(String pkg) {
        int i = PACKAGE_PRIORITY.indexOf(pkg);
        if (i >= 0) {
            return i;
        }
        return 100 + (pkg.startsWith("java.") ? 0 : pkg.startsWith("javax.") ? 1 : 2);
    }

    private static Snapshot build(List<JdkIndex.Entry> entries) {
        Map<String, String> map = new LinkedHashMap<>();
        Map<String, String> kinds = new HashMap<>();
        TreeSet<String> packages = new TreeSet<>();
        TreeSet<String> all = new TreeSet<>();
        java.util.Set<String> curated = new java.util.HashSet<>();
        for (String[] row : TABLE) {
            for (String name : row[1].split("\\s+")) {
                if (!name.isEmpty()) {
                    String fqn = row[0] + "." + name;
                    if (map.putIfAbsent(name, fqn) == null) {
                        curated.add(name);
                    }
                    packages.add(row[0]);
                    all.add(fqn);
                }
            }
        }
        Map<String, List<String>> bySimple = new HashMap<>();
        for (JdkIndex.Entry e : entries) {
            String simple = e.fqn().substring(e.fqn().lastIndexOf('.') + 1);
            packages.add(packageOf(e.fqn()));
            all.add(e.fqn());
            kinds.put(e.fqn(), e.kind());
            bySimple.computeIfAbsent(simple, k -> new ArrayList<>()).add(e.fqn());
        }
        Map<String, List<String>> alternatives = new HashMap<>();
        for (Map.Entry<String, List<String>> e : bySimple.entrySet()) {
            String simple = e.getKey();
            List<String> candidates = new ArrayList<>(e.getValue());
            candidates.sort(Comparator.comparingInt((String f) -> priority(packageOf(f))).thenComparing(f -> f));
            String primary = map.get(simple);
            if (primary == null) {
                primary = candidates.get(0);
                map.put(simple, primary);
            }
            for (String c : candidates) {
                if (!c.equals(primary)) {
                    alternatives.computeIfAbsent(simple, k -> new ArrayList<>()).add(c);
                }
            }
        }
        return new Snapshot(Collections.unmodifiableMap(map), alternatives, List.copyOf(packages), List.copyOf(all),
                kinds, curated);
    }
}
