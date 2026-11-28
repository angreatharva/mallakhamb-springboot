package com.mallakhamb.platform.web.query;

import com.mallakhamb.kernel.number.JsNumber;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * {@code qs.parse(str, { allowPrototypes: true, arrayLimit: 1000 })} as qs 6.17.1 does it, which is how Express 4.22
 * builds {@code req.query} (express/lib/utils.js {@code parseExtendedQueryString}); every other option at qs's
 * default (depth 5, parameterLimit 1000, duplicates "combine", strictMerge, no dots, no comma). Ported function for
 * function (parseValues, splitKeyIntoSegments, parseObject, utils.merge/combine/compact), including qs's overflow
 * and conflict marks, sparse arrays, and JavaScript's key order (array-index keys first).
 *
 * <p>Results are JavaScript-shaped: {@link JsObj} (a {@link Map} in JS key order), {@link List} and {@link String}.
 * The values here are as untyped as qs's (holes, overflow objects, primitives), so nullness is unchecked in this
 * class; the parity test holds it.
 */
@org.jspecify.annotations.NullUnmarked
public final class Qs {

    static final int ARRAY_LIMIT = 1000;
    private static final int DEPTH = 5;
    private static final int PARAMETER_LIMIT = 1000;

    /** A hole in a sparse JavaScript array. */
    private static final Object HOLE = new Object() {
        @Override
        public String toString() {
            return "<hole>";
        }
    };

    // ---- JavaScript shapes ----------------------------------------------------------------------------------------

    /** A JavaScript object: array-index keys first in numeric order, then the rest in insertion order. */
    public static final class JsObj extends AbstractMap<String, Object> {
        private final TreeMap<Long, Object> indices = new TreeMap<>();
        private final LinkedHashMap<String, Object> named = new LinkedHashMap<>();

        static boolean isIndex(String k) {
            int n = k.length();
            if (n == 0 || n > 10 || (n > 1 && k.charAt(0) == '0')) {
                return false;
            }
            for (int i = 0; i < n; i++) {
                if (k.charAt(i) < '0' || k.charAt(i) > '9') {
                    return false;
                }
            }
            return Long.parseLong(k) <= 4_294_967_294L;
        }

        @Override
        public @Nullable Object put(String key, Object value) {
            return isIndex(key) ? indices.put(Long.parseLong(key), value) : named.put(key, value);
        }

        @Override
        public @Nullable Object get(Object key) {
            String k = String.valueOf(key);
            return isIndex(k) ? indices.get(Long.parseLong(k)) : named.get(k);
        }

        @Override
        public boolean containsKey(Object key) {
            String k = String.valueOf(key);
            return isIndex(k) ? indices.containsKey(Long.parseLong(k)) : named.containsKey(k);
        }

        @Override
        public @Nullable Object remove(Object key) {
            String k = String.valueOf(key);
            return isIndex(k) ? indices.remove(Long.parseLong(k)) : named.remove(k);
        }

        /** {@code Object.keys(obj)}. */
        List<String> keys() {
            List<String> out = new ArrayList<>(indices.size() + named.size());
            indices.keySet().forEach(i -> out.add(Long.toString(i)));
            out.addAll(named.keySet());
            return out;
        }

        @Override
        public Set<Entry<String, Object>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Entry<String, Object>> iterator() {
                    List<Entry<String, Object>> entries = new ArrayList<>();
                    for (String k : keys()) {
                        entries.add(Map.entry(k, get(k)));
                    }
                    return entries.iterator();
                }

                @Override
                public int size() {
                    return indices.size() + named.size();
                }
            };
        }
    }

    /** A JavaScript array that may have holes ({@code obj[index] = leaf}). */
    static final class JsArr extends ArrayList<Object> {
        private static final long serialVersionUID = 1L;

        boolean has(int i) {
            return i < size() && get(i) != HOLE;
        }

        void put(int i, Object v) {
            while (size() <= i) {
                add(HOLE);
            }
            set(i, v);
        }
    }

    // ---- per-parse state: qs's side channels ----------------------------------------------------------------------

    private final IdentityHashMap<Object, Long> overflow = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Long> conflict = new IdentityHashMap<>();

    private Qs() {}

    /** {@code req.query} for a raw query string (null or empty: {@code {}}). */
    public static JsObj parse(@Nullable String str) {
        if (str == null || str.isEmpty()) {
            return new JsObj();
        }
        return new Qs().run(str);
    }

    private JsObj run(String str) {
        JsObj temp = parseValues(str);
        Object obj = new JsObj();
        for (String key : temp.keys()) {
            Object newObj = parseKeys(key, temp.get(key));
            obj = merge(obj, newObj);
        }
        compact(obj);
        return (JsObj) obj;
    }

    // ---- parseValues ------------------------------------------------------------------------------------------------

    private JsObj parseValues(String str) {
        JsObj obj = new JsObj(); // { __proto__: null }
        String clean = str.replaceAll("(?i)%5B", "[").replaceAll("(?i)%5D", "]");
        List<String> parts = split(clean, PARAMETER_LIMIT);
        for (String part : parts) {
            int bracketEquals = part.indexOf("]=");
            int pos = bracketEquals == -1 ? part.indexOf('=') : bracketEquals + 1;
            boolean emptyBracketKey = pos > 1 && part.substring(pos - 2, pos).equals("[]");
            String key;
            Object val;
            if (pos == -1) {
                key = decode(part);
                val = "";
            } else {
                key = decode(part.substring(0, pos));
                val = decode(part.substring(pos + 1));
            }
            if (emptyBracketKey && val instanceof List<?>) {
                JsArr wrapped = new JsArr();
                wrapped.add(val);
                val = wrapped;
            }
            boolean existing = obj.containsKey(key);
            if (existing) {
                obj.put(key, combine(obj.get(key), val)); // duplicates: "combine"
            } else {
                obj.put(key, val);
            }
        }
        return obj;
    }

    /** {@code str.split('&', limit)}. */
    private static List<String> split(String s, int limit) {
        List<String> out = new ArrayList<>();
        int start = 0;
        while (out.size() < limit) {
            int i = s.indexOf('&', start);
            if (i == -1) {
                out.add(s.substring(start));
                break;
            }
            out.add(s.substring(start, i));
            start = i + 1;
        }
        return out;
    }

    /** qs's {@code utils.decode} (utf-8): {@code +} to space, then {@code decodeURIComponent}, raw where it throws. */
    static String decode(String str) {
        if (str.indexOf('%') == -1) {
            return str.indexOf('+') == -1 ? str : str.replace('+', ' ');
        }
        String noPlus = str.replace('+', ' ');
        String decoded = decodeUriComponent(noPlus);
        return decoded == null ? noPlus : decoded;
    }

    private static @Nullable String decodeUriComponent(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c != '%') {
                out.append(c);
                i++;
                continue;
            }
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            while (i < s.length() && s.charAt(i) == '%') {
                if (i + 3 > s.length()) {
                    return null;
                }
                int hi = hex(s.charAt(i + 1));
                int lo = hex(s.charAt(i + 2));
                if (hi < 0 || lo < 0) {
                    return null;
                }
                bytes.write(hi << 4 | lo);
                i += 3;
            }
            try {
                out.append(java.nio.charset.StandardCharsets.UTF_8
                        .newDecoder()
                        .decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())));
            } catch (java.nio.charset.CharacterCodingException e) {
                return null;
            }
        }
        return out.toString();
    }

    private static int hex(char c) {
        return c < 0x80 ? Character.digit(c, 16) : -1;
    }

    // ---- keys -------------------------------------------------------------------------------------------------------

    private @Nullable Object parseKeys(String givenKey, Object val) {
        if (givenKey.isEmpty()) {
            return null;
        }
        return parseObject(splitKeyIntoSegments(givenKey), val);
    }

    static List<String> splitKeyIntoSegments(String key) {
        List<String> segments = new ArrayList<>();
        int first = key.indexOf('[');
        String parent = first >= 0 ? key.substring(0, first) : key;
        if (!parent.isEmpty()) {
            segments.add(parent);
        }
        int n = key.length();
        int open = first;
        int collected = 0;
        while (open >= 0 && collected < DEPTH) {
            int level = 1;
            int i = open + 1;
            int close = -1;
            while (i < n && close < 0) {
                char cu = key.charAt(i);
                if (cu == '[') {
                    level++;
                } else if (cu == ']') {
                    level--;
                    if (level == 0) {
                        close = i;
                    }
                }
                i++;
            }
            if (close < 0) {
                segments.add("[" + key.substring(open) + "]");
                return segments;
            }
            segments.add(key.substring(open, close + 1));
            collected++;
            open = key.indexOf('[', close + 1);
        }
        if (open >= 0) {
            segments.add("[" + key.substring(open) + "]");
        }
        return segments;
    }

    private static String stripWrappingBrackets(String key) {
        return key.length() >= 2 && key.charAt(0) == '[' && key.charAt(key.length() - 1) == ']'
                ? key.substring(1, key.length() - 1)
                : key;
    }

    private Object parseObject(List<String> chain, Object val) {
        Object leaf = val;
        for (int i = chain.size() - 1; i >= 0; i--) {
            Object obj;
            String root = chain.get(i);
            if (root.equals("[]")) {
                obj = overflow.containsKey(leaf) ? leaf : combine(new JsArr(), leaf);
            } else {
                JsObj o = new JsObj();
                obj = o;
                String cleanRoot = stripWrappingBrackets(root);
                double index = parseInt(cleanRoot);
                boolean validIndex = !Double.isNaN(index)
                        && !root.equals(cleanRoot)
                        && JsNumber.toString(index).equals(cleanRoot)
                        && index >= 0;
                if (validIndex && index < ARRAY_LIMIT) {
                    JsArr arr = new JsArr();
                    arr.put((int) index, leaf);
                    obj = arr;
                } else if (validIndex) {
                    o.put(cleanRoot, leaf);
                    overflow.put(o, (long) index);
                } else if (!cleanRoot.equals("__proto__")) {
                    o.put(cleanRoot, leaf);
                }
            }
            leaf = obj;
        }
        return leaf;
    }

    /** JS {@code parseInt(s, 10)}: whitespace, a sign, the longest run of digits; NaN if none. */
    static double parseInt(String s) {
        int i = 0;
        while (i < s.length() && com.mallakhamb.platform.json.JsStrings.isSpace(s.charAt(i))) {
            i++;
        }
        boolean negative = false;
        if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
            negative = s.charAt(i) == '-';
            i++;
        }
        int start = i;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            i++;
        }
        if (i == start) {
            return Double.NaN;
        }
        double v = Double.parseDouble(s.substring(start, i));
        return negative ? -v : v;
    }

    // ---- utils ------------------------------------------------------------------------------------------------------

    private static boolean isObject(@Nullable Object v) {
        return v instanceof JsObj || v instanceof List<?>;
    }

    private static boolean truthy(@Nullable Object v) {
        return v != null && v != HOLE && !"".equals(v) && !Boolean.FALSE.equals(v);
    }

    /** {@code [].concat(a, b)}: arrays spread (holes kept), anything else appended. */
    private static JsArr concat(Object a, Object b) {
        JsArr out = new JsArr();
        for (Object x : new Object[] {a, b}) {
            if (x instanceof List<?> l) {
                out.addAll(l);
            } else {
                out.add(x);
            }
        }
        return out;
    }

    private static int countElements(List<?> arr) {
        int n = 0;
        for (Object o : arr) {
            if (o != HOLE) {
                n++;
            }
        }
        return n;
    }

    private static JsObj arrayToObject(List<?> source) {
        JsObj obj = new JsObj();
        for (int i = 0; i < source.size(); i++) {
            if (source.get(i) != HOLE) {
                obj.put(Integer.toString(i), source.get(i));
            }
        }
        return obj;
    }

    private Object markOverflow(Object obj, long maxIndex) {
        overflow.put(obj, maxIndex);
        return obj;
    }

    /** {@code utils.combine(a, b, arrayLimit)}. */
    private Object combine(Object a, Object b) {
        if (overflow.containsKey(a)) {
            List<?> bValues = b instanceof List<?> l ? l : List.of(b);
            long newIndex = overflow.get(a);
            JsObj target = (JsObj) a;
            for (Object v : bValues) {
                newIndex++;
                target.put(Long.toString(newIndex), v);
            }
            overflow.put(a, newIndex);
            return a;
        }
        JsArr result = concat(a, b);
        if (result.size() > ARRAY_LIMIT) {
            return markOverflow(arrayToObject(result), result.size() - 1);
        }
        return result;
    }

    /** {@code limitedPair(first, second)}: a pair, never over the limit at 1000. */
    private static JsArr pair(Object first, Object second) {
        JsArr p = new JsArr();
        p.add(first);
        p.add(second);
        return p;
    }

    private static long maxNumericIndex(JsObj obj, long min) {
        long max = min;
        for (String k : obj.keys()) {
            double num = parseInt(k);
            if (!Double.isNaN(num) && JsNumber.toString(num).equals(k) && num > max) {
                max = (long) num;
            }
        }
        return max;
    }

    /** {@code utils.merge(target, source, { arrayLimit: 1000, allowPrototypes: true, strictMerge: true })}. */
    @SuppressWarnings("unchecked")
    private Object merge(Object target, @Nullable Object source) {
        if (!truthy(source)) {
            return target;
        }
        if (!isObject(source)) {
            if (target instanceof JsArr arr) {
                int nextIndex = arr.size();
                if (countElements(arr) >= ARRAY_LIMIT) {
                    JsArr joined = concat(arr, source);
                    return markOverflow(arrayToObject(joined), nextIndex);
                }
                arr.put(nextIndex, source);
            } else if (target instanceof JsObj obj) {
                if (overflow.containsKey(obj)) {
                    long newIndex = overflow.get(obj) + 1;
                    obj.put(Long.toString(newIndex), source);
                    overflow.put(obj, newIndex);
                } else if (conflict.containsKey(obj)) {
                    long next = conflict.get(obj) + 1;
                    obj.put(Long.toString(next), source);
                    conflict.put(obj, next);
                } else {
                    JsArr p = pair(obj, source);
                    conflict.put(p, 1L);
                    return p;
                }
            } else {
                return pair(target, source);
            }
            return target;
        }
        if (!truthy(target) || !isObject(target)) {
            if (overflow.containsKey(source)) {
                JsObj src = (JsObj) source;
                JsObj result = new JsObj();
                result.put("0", target);
                for (String k : src.keys()) {
                    result.put(JsNumber.toString(parseInt(k) + 1), src.get(k));
                }
                return markOverflow(result, overflow.get(source) + 1);
            }
            JsArr combined = concat(target, source);
            if (combined.size() > ARRAY_LIMIT) {
                return markOverflow(arrayToObject(combined), combined.size() - 1);
            }
            return combined;
        }
        Object mergeTarget = target;
        if (target instanceof JsArr arr && !(source instanceof List<?>)) {
            JsObj asObj = arrayToObject(arr);
            if (conflict.containsKey(arr)) {
                conflict.put(asObj, (long) arr.size() - 1);
            }
            mergeTarget = asObj;
        }
        if (target instanceof JsArr arr && source instanceof List<?> src) {
            for (int i = 0; i < src.size(); i++) {
                Object item = src.get(i);
                if (item == HOLE) {
                    continue; // forEach skips holes
                }
                if (arr.has(i)) {
                    Object targetItem = arr.get(i);
                    if (isObject(targetItem) && isObject(item)) {
                        arr.set(i, merge(targetItem, item));
                    } else {
                        arr.put(arr.size(), item);
                    }
                } else {
                    arr.put(i, item);
                }
            }
            if (countElements(arr) > ARRAY_LIMIT) {
                return markOverflow(arrayToObject(arr), arr.size() - 1);
            }
            return arr;
        }
        JsObj acc = (JsObj) mergeTarget;
        List<String> keys;
        if (source instanceof JsObj s) {
            keys = s.keys();
        } else {
            keys = new ArrayList<>();
            List<?> l = (List<?>) source;
            for (int i = 0; i < l.size(); i++) {
                if (l.get(i) != HOLE) {
                    keys.add(Integer.toString(i));
                }
            }
        }
        for (String key : keys) {
            Object value = source instanceof JsObj s ? s.get(key) : ((List<Object>) source).get(Integer.parseInt(key));
            if (acc.containsKey(key)) {
                acc.put(key, merge(acc.get(key), value));
            } else {
                acc.put(key, value);
            }
            if (overflow.containsKey(source) && !overflow.containsKey(acc)) {
                overflow.put(acc, maxNumericIndex(acc, overflow.get(source)));
            }
            if (overflow.containsKey(acc)) {
                double keyNum = parseInt(key);
                if (!Double.isNaN(keyNum)
                        && JsNumber.toString(keyNum).equals(key)
                        && keyNum >= 0
                        && keyNum > overflow.get(acc)) {
                    overflow.put(acc, (long) keyNum);
                }
            }
            if (conflict.containsKey(acc)) {
                double conflictKey = parseInt(key);
                if (!Double.isNaN(conflictKey)
                        && JsNumber.toString(conflictKey).equals(key)
                        && conflictKey > conflict.get(acc)) {
                    conflict.put(acc, (long) conflictKey);
                }
            }
        }
        return acc;
    }

    /** {@code utils.compact}: every nested array loses its holes (the top level is an object). */
    private static void compact(Object value) {
        IdentityHashMap<Object, Boolean> refs = new IdentityHashMap<>();
        List<Object[]> queue = new ArrayList<>(); // {container, key}
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("o", value);
        queue.add(new Object[] {root, "o"});
        for (int i = 0; i < queue.size(); i++) {
            Object obj = get(queue.get(i)[0], queue.get(i)[1]);
            if (!(obj instanceof Map<?, ?>) && !(obj instanceof List<?>)) {
                continue;
            }
            for (Object key : keysOf(obj)) {
                Object val = get(obj, key);
                if (isObject(val) && !refs.containsKey(val)) {
                    queue.add(new Object[] {obj, key});
                    refs.put(val, true);
                }
            }
        }
        while (queue.size() > 1) {
            Object[] item = queue.removeLast();
            Object obj = get(item[0], item[1]);
            if (obj instanceof List<?> arr) {
                JsArr compacted = new JsArr();
                for (Object o : arr) {
                    if (o != HOLE) {
                        compacted.add(o);
                    }
                }
                set(item[0], item[1], compacted);
            }
        }
    }

    private static List<Object> keysOf(Object obj) {
        List<Object> out = new ArrayList<>();
        if (obj instanceof JsObj o) {
            out.addAll(o.keys());
        } else if (obj instanceof Map<?, ?> m) {
            out.addAll(m.keySet());
        } else if (obj instanceof List<?> l) {
            for (int i = 0; i < l.size(); i++) {
                if (l.get(i) != HOLE) {
                    out.add(i);
                }
            }
        }
        return out;
    }

    private static @Nullable Object get(Object container, Object key) {
        if (container instanceof List<?> l) {
            return l.get((Integer) key);
        }
        return ((Map<?, ?>) container).get(key);
    }

    @SuppressWarnings("unchecked")
    private static void set(Object container, Object key, Object value) {
        if (container instanceof List<?> l) {
            ((List<Object>) l).set((Integer) key, value);
        } else {
            ((Map<Object, Object>) container).put(key, value);
        }
    }
}
