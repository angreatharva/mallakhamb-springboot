package com.mallakhamb.engines.js;

import java.util.List;

/**
 * V8's {@code Array.prototype.sort} (third_party/v8/builtins/array-sort.tq: TimSort with binary insertion for short
 * runs and galloping merges), step for step, so a comparator that is not transitive (ties within an epsilon: finding
 * F16) orders exactly as Node orders. The comparator's result is read as V8 reads it: NaN is 0. Pinned by the
 * {@code jssort} golden vectors (arrays up to several hundred elements) and by every engine that sorts.
 */
public final class JsSort {

    /** {@code comparefn(a, b)}, its result as a JS number. */
    @FunctionalInterface
    public interface Comparator<T> {
        double compare(T a, T b);
    }

    private static final int MIN_GALLOP = 7;

    private JsSort() {}

    /** Sorts {@code list} in place as V8 does. */
    public static <T> void sort(List<T> list, Comparator<? super T> cmp) {
        int n = list.size();
        if (n < 2) {
            return;
        }
        @SuppressWarnings("unchecked")
        T[] a = (T[]) list.toArray();
        new State<T>(a, cmp).run();
        for (int i = 0; i < n; i++) {
            list.set(i, a[i]);
        }
    }

    private static final class State<T> {
        final T[] a;
        final Comparator<? super T> cmp;
        int minGallop = MIN_GALLOP;
        final int[] runBase = new int[85];
        final int[] runLength = new int[85];
        int stackSize;

        State(T[] a, Comparator<? super T> cmp) {
            this.a = a;
            this.cmp = cmp;
        }

        double compare(T x, T y) {
            double v = cmp.compare(x, y);
            return Double.isNaN(v) ? 0 : v;
        }

        void run() {
            int remaining = a.length;
            int low = 0;
            int minRun = minRunLength(remaining);
            while (remaining != 0) {
                int current = countAndMakeRun(low, low + remaining);
                if (current < minRun) {
                    int forced = Math.min(minRun, remaining);
                    binaryInsertionSort(low, low + current, low + forced);
                    current = forced;
                }
                runBase[stackSize] = low;
                runLength[stackSize] = current;
                stackSize++;
                mergeCollapse();
                low += current;
                remaining -= current;
            }
            mergeForceCollapse();
        }

        static int minRunLength(int nArg) {
            int n = nArg;
            int r = 0;
            while (n >= 64) {
                r |= n & 1;
                n >>= 1;
            }
            return n + r;
        }

        int countAndMakeRun(int lowArg, int high) {
            int low = lowArg + 1;
            if (low == high) {
                return 1;
            }
            int runLength = 2;
            T elementLow = a[low];
            T elementLowPre = a[low - 1];
            double order = compare(elementLow, elementLowPre);
            boolean isDescending = order < 0;
            T previous = elementLow;
            for (int idx = low + 1; idx < high; ++idx) {
                T current = a[idx];
                order = compare(current, previous);
                if (isDescending) {
                    if (order >= 0) {
                        break;
                    }
                } else {
                    if (order < 0) {
                        break;
                    }
                }
                previous = current;
                ++runLength;
            }
            if (isDescending) {
                reverse(lowArg, lowArg + runLength);
            }
            return runLength;
        }

        void reverse(int from, int to) {
            int low = from;
            int high = to - 1;
            while (low < high) {
                T t = a[low];
                a[low] = a[high];
                a[high] = t;
                low++;
                high--;
            }
        }

        void binaryInsertionSort(int low, int startArg, int high) {
            int start = low == startArg ? startArg + 1 : startArg;
            for (; start < high; ++start) {
                T pivot = a[start];
                int left = low;
                int right = start;
                while (left < right) {
                    int mid = left + ((right - left) >> 1);
                    double order = compare(pivot, a[mid]);
                    if (order < 0) {
                        right = mid;
                    } else {
                        left = mid + 1;
                    }
                }
                for (int p = start; p > left; --p) {
                    a[p] = a[p - 1];
                }
                a[left] = pivot;
            }
        }

        boolean runInvariantEstablished(int n) {
            if (n < 2) {
                return true;
            }
            return runLength[n - 2] > runLength[n - 1] + runLength[n];
        }

        void mergeCollapse() {
            while (stackSize > 1) {
                int n = stackSize - 2;
                if (!runInvariantEstablished(n + 1) || !runInvariantEstablished(n)) {
                    if (runLength[n - 1] < runLength[n + 1]) {
                        --n;
                    }
                    mergeAt(n);
                } else if (runLength[n] <= runLength[n + 1]) {
                    mergeAt(n);
                } else {
                    break;
                }
            }
        }

        void mergeForceCollapse() {
            while (stackSize > 1) {
                int n = stackSize - 2;
                if (n > 0 && runLength[n - 1] < runLength[n + 1]) {
                    --n;
                }
                mergeAt(n);
            }
        }

        void mergeAt(int i) {
            int baseA = runBase[i];
            int lengthA = runLength[i];
            int baseB = runBase[i + 1];
            int lengthB = runLength[i + 1];
            runLength[i] = lengthA + lengthB;
            if (i == stackSize - 3) {
                runBase[i + 1] = runBase[i + 2];
                runLength[i + 1] = runLength[i + 2];
            }
            stackSize--;
            T keyRight = a[baseB];
            int k = gallopRight(a, keyRight, baseA, lengthA, 0);
            baseA += k;
            lengthA -= k;
            if (lengthA == 0) {
                return;
            }
            T keyLeft = a[baseA + lengthA - 1];
            lengthB = gallopLeft(a, keyLeft, baseB, lengthB, lengthB - 1);
            if (lengthB == 0) {
                return;
            }
            if (lengthA <= lengthB) {
                mergeLow(baseA, lengthA, baseB, lengthB);
            } else {
                mergeHigh(baseA, lengthA, baseB, lengthB);
            }
        }

        int gallopLeft(T[] array, T key, int base, int length, int hint) {
            int lastOfs = 0;
            int offset = 1;
            T baseHintElement = array[base + hint];
            double order = compare(baseHintElement, key);
            if (order < 0) {
                int maxOfs = length - hint;
                while (offset < maxOfs) {
                    T offsetElement = array[base + hint + offset];
                    order = compare(offsetElement, key);
                    if (order >= 0) {
                        break;
                    }
                    lastOfs = offset;
                    offset = (offset << 1) + 1;
                    if (offset <= 0) {
                        offset = maxOfs;
                    }
                }
                if (offset > maxOfs) {
                    offset = maxOfs;
                }
                lastOfs = lastOfs + hint;
                offset = offset + hint;
            } else {
                int maxOfs = hint + 1;
                while (offset < maxOfs) {
                    T offsetElement = array[base + hint - offset];
                    order = compare(offsetElement, key);
                    if (order < 0) {
                        break;
                    }
                    lastOfs = offset;
                    offset = (offset << 1) + 1;
                    if (offset <= 0) {
                        offset = maxOfs;
                    }
                }
                if (offset > maxOfs) {
                    offset = maxOfs;
                }
                int tmp = lastOfs;
                lastOfs = hint - offset;
                offset = hint - tmp;
            }
            lastOfs++;
            while (lastOfs < offset) {
                int m = lastOfs + ((offset - lastOfs) >> 1);
                order = compare(array[base + m], key);
                if (order < 0) {
                    lastOfs = m + 1;
                } else {
                    offset = m;
                }
            }
            return offset;
        }

        int gallopRight(T[] array, T key, int base, int length, int hint) {
            int lastOfs = 0;
            int offset = 1;
            T baseHintElement = array[base + hint];
            double order = compare(key, baseHintElement);
            if (order < 0) {
                int maxOfs = hint + 1;
                while (offset < maxOfs) {
                    T offsetElement = array[base + hint - offset];
                    order = compare(key, offsetElement);
                    if (order >= 0) {
                        break;
                    }
                    lastOfs = offset;
                    offset = (offset << 1) + 1;
                    if (offset <= 0) {
                        offset = maxOfs;
                    }
                }
                if (offset > maxOfs) {
                    offset = maxOfs;
                }
                int tmp = lastOfs;
                lastOfs = hint - offset;
                offset = hint - tmp;
            } else {
                int maxOfs = length - hint;
                while (offset < maxOfs) {
                    T offsetElement = array[base + hint + offset];
                    order = compare(key, offsetElement);
                    if (order < 0) {
                        break;
                    }
                    lastOfs = offset;
                    offset = (offset << 1) + 1;
                    if (offset <= 0) {
                        offset = maxOfs;
                    }
                }
                if (offset > maxOfs) {
                    offset = maxOfs;
                }
                lastOfs = lastOfs + hint;
                offset = offset + hint;
            }
            lastOfs++;
            while (lastOfs < offset) {
                int m = lastOfs + ((offset - lastOfs) >> 1);
                order = compare(key, array[base + m]);
                if (order < 0) {
                    offset = m;
                } else {
                    lastOfs = m + 1;
                }
            }
            return offset;
        }

        @SuppressWarnings("unchecked")
        void mergeLow(int baseA, int lengthAArg, int baseB, int lengthBArg) {
            int lengthA = lengthAArg;
            int lengthB = lengthBArg;
            T[] temp = (T[]) new Object[lengthA];
            System.arraycopy(a, baseA, temp, 0, lengthA);
            int dest = baseA;
            int cursorTemp = 0;
            int cursorB = baseB;
            a[dest++] = a[cursorB++];
            boolean copyB = false;
            outer:
            do {
                if (--lengthB == 0) {
                    break outer;
                }
                if (lengthA == 1) {
                    copyB = true;
                    break outer;
                }
                int gallop = minGallop;
                while (true) {
                    int winsA = 0;
                    int winsB = 0;
                    while (true) {
                        double order = compare(a[cursorB], temp[cursorTemp]);
                        if (order < 0) {
                            a[dest++] = a[cursorB++];
                            ++winsB;
                            --lengthB;
                            winsA = 0;
                            if (lengthB == 0) {
                                break outer;
                            }
                            if (winsB >= gallop) {
                                break;
                            }
                        } else {
                            a[dest++] = temp[cursorTemp++];
                            ++winsA;
                            --lengthA;
                            winsB = 0;
                            if (lengthA == 1) {
                                copyB = true;
                                break outer;
                            }
                            if (winsA >= gallop) {
                                break;
                            }
                        }
                    }
                    ++gallop;
                    boolean first = true;
                    while (winsA >= MIN_GALLOP || winsB >= MIN_GALLOP || first) {
                        first = false;
                        gallop = Math.max(1, gallop - 1);
                        minGallop = gallop;
                        winsA = gallopRight(temp, a[cursorB], cursorTemp, lengthA, 0);
                        if (winsA > 0) {
                            System.arraycopy(temp, cursorTemp, a, dest, winsA);
                            dest += winsA;
                            cursorTemp += winsA;
                            lengthA -= winsA;
                            if (lengthA == 1) {
                                copyB = true;
                                break outer;
                            }
                            if (lengthA == 0) {
                                break outer;
                            }
                        }
                        a[dest++] = a[cursorB++];
                        if (--lengthB == 0) {
                            break outer;
                        }
                        winsB = gallopLeft(a, temp[cursorTemp], cursorB, lengthB, 0);
                        if (winsB > 0) {
                            System.arraycopy(a, cursorB, a, dest, winsB);
                            dest += winsB;
                            cursorB += winsB;
                            lengthB -= winsB;
                            if (lengthB == 0) {
                                break outer;
                            }
                        }
                        a[dest++] = temp[cursorTemp++];
                        if (--lengthA == 1) {
                            copyB = true;
                            break outer;
                        }
                    }
                    ++gallop;
                    minGallop = gallop;
                }
            } while (false);
            if (copyB) {
                System.arraycopy(a, cursorB, a, dest, lengthB);
                a[dest + lengthB] = temp[cursorTemp];
            } else if (lengthA > 0) {
                System.arraycopy(temp, cursorTemp, a, dest, lengthA);
            }
        }

        @SuppressWarnings("unchecked")
        void mergeHigh(int baseA, int lengthAArg, int baseB, int lengthBArg) {
            int lengthA = lengthAArg;
            int lengthB = lengthBArg;
            T[] temp = (T[]) new Object[lengthB];
            System.arraycopy(a, baseB, temp, 0, lengthB);
            int dest = baseB + lengthB - 1;
            int cursorTemp = lengthB - 1;
            int cursorA = baseA + lengthA - 1;
            a[dest--] = a[cursorA--];
            boolean copyA = false;
            outer:
            do {
                if (--lengthA == 0) {
                    break outer;
                }
                if (lengthB == 1) {
                    copyA = true;
                    break outer;
                }
                int gallop = minGallop;
                while (true) {
                    int winsA = 0;
                    int winsB = 0;
                    while (true) {
                        double order = compare(temp[cursorTemp], a[cursorA]);
                        if (order < 0) {
                            a[dest--] = a[cursorA--];
                            ++winsA;
                            --lengthA;
                            winsB = 0;
                            if (lengthA == 0) {
                                break outer;
                            }
                            if (winsA >= gallop) {
                                break;
                            }
                        } else {
                            a[dest--] = temp[cursorTemp--];
                            ++winsB;
                            --lengthB;
                            winsA = 0;
                            if (lengthB == 1) {
                                copyA = true;
                                break outer;
                            }
                            if (winsB >= gallop) {
                                break;
                            }
                        }
                    }
                    ++gallop;
                    boolean first = true;
                    while (winsA >= MIN_GALLOP || winsB >= MIN_GALLOP || first) {
                        first = false;
                        gallop = Math.max(1, gallop - 1);
                        minGallop = gallop;
                        int k = gallopRight(a, temp[cursorTemp], baseA, lengthA, lengthA - 1);
                        winsA = lengthA - k;
                        if (winsA > 0) {
                            dest -= winsA;
                            cursorA -= winsA;
                            System.arraycopy(a, cursorA + 1, a, dest + 1, winsA);
                            lengthA -= winsA;
                            if (lengthA == 0) {
                                break outer;
                            }
                        }
                        a[dest--] = temp[cursorTemp--];
                        if (--lengthB == 1) {
                            copyA = true;
                            break outer;
                        }
                        k = gallopLeft(temp, a[cursorA], 0, lengthB, lengthB - 1);
                        winsB = lengthB - k;
                        if (winsB > 0) {
                            dest -= winsB;
                            cursorTemp -= winsB;
                            System.arraycopy(temp, cursorTemp + 1, a, dest + 1, winsB);
                            lengthB -= winsB;
                            if (lengthB == 1) {
                                copyA = true;
                                break outer;
                            }
                            if (lengthB == 0) {
                                break outer;
                            }
                        }
                        a[dest--] = a[cursorA--];
                        if (--lengthA == 0) {
                            break outer;
                        }
                    }
                    ++gallop;
                    minGallop = gallop;
                }
            } while (false);
            if (copyA) {
                dest -= lengthA;
                cursorA -= lengthA;
                System.arraycopy(a, cursorA + 1, a, dest + 1, lengthA);
                a[dest] = temp[cursorTemp];
            } else if (lengthB > 0) {
                System.arraycopy(temp, 0, a, dest - (lengthB - 1), lengthB);
            }
        }
    }
}
