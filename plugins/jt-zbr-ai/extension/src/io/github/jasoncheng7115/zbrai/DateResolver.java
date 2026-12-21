/*
 * jt-zbr-ai - AI features for Zimbra
 * Copyright (C) 2026 Jason Cheng (jasoncheng7115)
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */
package io.github.jasoncheng7115.zbrai;

import java.text.Normalizer;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.2.0: the dates of a sentence's relative time expressions, computed on the server (zh, en, ja): 今天 / 昨天 / 前天,
 * N 天前, 這兩天 / 過去一週, 上週 / 上上週 / 這週 and their weekdays, 上個月 / 先月 / 月初 / 月底 / 先月末 / 上旬 ..., 上一季 / Q4,
 * 上半年, 今年 / 去年 / 年底 / 年初, 去年這時候, a year (2025年), a month (11月, 去年 12 月, early november) and a day
 * (2026-12-05, 12月5日). Weeks start on Monday (as in the prompt's date hints). The caller only CORRECTS dates the AI
 * already set (SearchCriteria.datesResolved); this class never decides whether a date is wanted.
 *
 * Pure Java, no Zimbra classes; every pattern is bounded (no nested quantifiers) and the input is capped.
 */
final class DateResolver {

    private DateResolver() {
    }

    /** a resolved expression: the first and the last day (both included) and where it is in the sentence */
    static final class Range {
        final LocalDate after, before;
        final int start, end;
        final String expr;

        Range(LocalDate after, LocalDate before, int start, int end, String expr) {
            this.after = after;
            this.before = before;
            this.start = start;
            this.end = end;
            this.expr = expr;
        }
    }

    private interface Rule {
        /** the range for this match, or null (the match is then ignored) */
        LocalDate[] apply(Matcher m, LocalDate today);
    }

    private static final class Entry {
        final Pattern p;
        final Rule r;

        Entry(String regex, Rule r) {
            this.p = Pattern.compile(regex);
            this.r = r;
        }
    }

    private static final int MAX_INPUT = 500;

    // ---------------------------------------------------------------- words

    private static final String WD_ZH = "(?:週|周|星期|禮拜|礼拜)";
    private static final String WD_DAY_ZH = "([一二三四五六日天1-7])(?![個个次些位件封])";
    private static final String WD_JA = "([月火水木金土日])曜日?";
    private static final String WD_EN = "(monday|tuesday|wednesday|thursday|friday|saturday|sunday)";
    private static final String MONTH_EN = "(january|february|march|april|june|july|august|september|october|november|december|jan|feb|mar|apr|"
        + "jun|jul|aug|sept|sep|oct|nov|dec)";
    private static final String NUM = "([0-9]{1,2}|十[一二]|[一二兩两三四五六七八九十])";
    private static final String LAST_WEEK = "(?:上上(?:個|个)?(?:週|周|星期|禮拜|礼拜)|先々週|先先週|the week before last|two weeks ago|2 weeks ago)";

    static int num(String s) {
        if (s == null || s.isEmpty()) {
            return -1;
        }
        if (s.chars().allMatch(Character::isDigit)) {
            return Integer.parseInt(s);
        }
        switch (s) {
            case "一": return 1;
            case "二": case "兩": case "两": return 2;
            case "三": return 3;
            case "四": return 4;
            case "五": return 5;
            case "六": return 6;
            case "七": return 7;
            case "八": return 8;
            case "九": return 9;
            case "十": return 10;
            case "十一": return 11;
            case "十二": return 12;
            default: return -1;
        }
    }

    private static DayOfWeek weekday(String zh, String ja, String en) {
        if (zh != null) {
            int i = "一二三四五六".indexOf(zh);
            if (i >= 0) {
                return DayOfWeek.of(i + 1);
            }
            if (zh.equals("日") || zh.equals("天") || zh.equals("7")) {
                return DayOfWeek.SUNDAY;
            }
            int n = num(zh);
            return n >= 1 && n <= 7 ? DayOfWeek.of(n) : null;
        }
        if (ja != null) {
            int i = "月火水木金土日".indexOf(ja);
            return i >= 0 ? DayOfWeek.of(i + 1) : null;
        }
        if (en != null) {
            return DayOfWeek.valueOf(en.toUpperCase(Locale.ROOT));
        }
        return null;
    }

    private static int month(String en) {
        String[] names = { "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec" };
        String k = en.toLowerCase(Locale.ROOT);
        for (int i = 0; i < names.length; i++) {
            if (k.startsWith(names[i])) {
                return i + 1;
            }
        }
        return -1;
    }

    // ---------------------------------------------------------------- ranges

    private static LocalDate[] day(LocalDate d) {
        return new LocalDate[] { d, d };
    }

    private static LocalDate monday(LocalDate d) {
        return d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    /** the week n weeks before today's week (0: this week) */
    private static LocalDate[] week(LocalDate today, int back) {
        LocalDate m = monday(today).minusWeeks(back);
        return new LocalDate[] { m, m.plusDays(6) };
    }

    private static LocalDate[] monthOf(int year, int month) {
        LocalDate first = LocalDate.of(year, month, 1);
        return new LocalDate[] { first, first.with(TemporalAdjusters.lastDayOfMonth()) };
    }

    /** a month without a year: the latest such month that is not in the future */
    private static LocalDate[] latestMonth(LocalDate today, int month) {
        if (month < 1 || month > 12) {
            return null;
        }
        int year = month > today.getMonthValue() ? today.getYear() - 1 : today.getYear();
        return monthOf(year, month);
    }

    /** part of a month: 1 (days 1-10), 2 (11-20), 3 (21-end) */
    private static LocalDate[] part(LocalDate[] month, int part) {
        if (month == null) {
            return null;
        }
        LocalDate f = month[0];
        return part == 1 ? new LocalDate[] { f, f.plusDays(9) } : part == 2 ? new LocalDate[] { f.plusDays(10), f.plusDays(19) }
            : new LocalDate[] { f.plusDays(20), month[1] };
    }

    private static int partOf(String suffix) {
        if (suffix == null) {
            return 0;
        }
        String s = suffix.toLowerCase(Locale.ROOT);
        if (s.matches("初|初め|はじめ|頭|上旬|early|beginning of|start of")) {
            return 1;
        }
        if (s.matches("中旬|mid|middle of")) {
            return 2;
        }
        if (s.matches("底|末|下旬|late|end of")) {
            return 3;
        }
        return 0;
    }

    private static LocalDate[] quarter(int year, int q) {
        if (q < 1 || q > 4) {
            return null;
        }
        LocalDate f = LocalDate.of(year, (q - 1) * 3 + 1, 1);
        return new LocalDate[] { f, f.plusMonths(3).minusDays(1) };
    }

    /** a quarter without a year: this year's when it has started, else last year's */
    private static LocalDate[] latestQuarter(LocalDate today, int q) {
        LocalDate[] r = quarter(today.getYear(), q);
        return r != null && r[0].isAfter(today) ? quarter(today.getYear() - 1, q) : r;
    }

    private static LocalDate[] half(int year, int h) {
        return h == 1 ? new LocalDate[] { LocalDate.of(year, 1, 1), LocalDate.of(year, 6, 30) }
            : new LocalDate[] { LocalDate.of(year, 7, 1), LocalDate.of(year, 12, 31) };
    }

    private static LocalDate[] year(int y) {
        return y < 1990 || y > 2100 ? null : new LocalDate[] { LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31) };
    }

    /** 去年 / 今年 / 2025 (年) / last year / this year -> the year, or Integer.MIN_VALUE when not a year word */
    private static int yearWord(String w, LocalDate today) {
        if (w == null) {
            return Integer.MIN_VALUE;
        }
        String s = w.trim().toLowerCase(Locale.ROOT).replace("年", "").replace("的", "").replace("の", "").trim();
        switch (s) {
            case "去": case "昨": case "last year": case "previous year": return today.getYear() - 1;
            case "今": case "本": case "this year": return today.getYear();
            default:
                return s.matches("[0-9]{4}") ? Integer.parseInt(s) : Integer.MIN_VALUE;
        }
    }

    // ---------------------------------------------------------------- the rules (longest and most specific first)

    private static final String YEAR_W = "(去年|今年|本年|昨年|[0-9]{4}\\s?年?|last year|this year)";
    private static final List<Entry> RULES = new ArrayList<>();

    static {
        // a whole date: 2026-12-05, 2026/12/5, 2026年12月5日, 12月5日 / 12月5號
        RULES.add(new Entry("([0-9]{4})[-/.]([0-9]{1,2})[-/.]([0-9]{1,2})", (m, t) -> safeDay(num4(m.group(1)), num(m.group(2)), num(m.group(3)))));
        RULES.add(new Entry("([0-9]{4})\\s?年\\s?([0-9]{1,2})\\s?月\\s?([0-9]{1,2})\\s?[日號号]", (m, t) -> safeDay(num4(m.group(1)), num(m.group(2)), num(m.group(3)))));
        RULES.add(new Entry("(?<![0-9])([0-9]{1,2})\\s?月\\s?([0-9]{1,2})\\s?[日號号]", (m, t) -> {
            int mo = num(m.group(1)), d = num(m.group(2));
            LocalDate[] r = safeDay(t.getYear(), mo, d);
            return r != null && r[0].isAfter(t) ? safeDay(t.getYear() - 1, mo, d) : r;
        }));
        // an English day: december 1, dec 1st, 1 december, the 5th of december
        RULES.add(new Entry("(?<![a-z])" + MONTH_EN + "\\.?\\s([0-9]{1,2})(?:st|nd|rd|th)?(?![0-9])(?:,?\\s((?:19|20)[0-9]{2}))?", (m, t) -> {
            int mo = month(m.group(1)), d = num(m.group(2));
            if (m.group(3) != null) {
                return safeDay(num4(m.group(3)), mo, d);
            }
            LocalDate[] r = safeDay(t.getYear(), mo, d);
            return r != null && r[0].isAfter(t) ? safeDay(t.getYear() - 1, mo, d) : r;
        }));
        RULES.add(new Entry("(?<![0-9])([0-9]{1,2})(?:st|nd|rd|th)?\\s(?:of\\s)?" + MONTH_EN + "(?![a-z])", (m, t) -> {
            int mo = month(m.group(2)), d = num(m.group(1));
            LocalDate[] r = safeDay(t.getYear(), mo, d);
            return r != null && r[0].isAfter(t) ? safeDay(t.getYear() - 1, mo, d) : r;
        }));
        // this time last year: a month either side of the same day a year ago
        RULES.add(new Entry("去年(?:這|这|此)?(?:個|个)?(?:時候|时候|時間|时间|時|时|同期)|去年同期|(?:去年|昨年)の(?:今頃|この時期|同じ時期|同時期)"
            + "|(?:around |about )?(?:this|the same) time last year", (m, t) -> {
                LocalDate d = t.minusYears(1);
                return new LocalDate[] { d.minusMonths(1), d.plusMonths(1) };
            }));
        // year + quarter / half / end / start / month
        RULES.add(new Entry(YEAR_W + "\\s?(?:的|の)?\\s?(?:q([1-4])|第\\s?([一二三四1-4])\\s?(?:季|四半期)|([1-4])q)", (m, t) -> {
            int y = yearWord(m.group(1), t);
            int q = m.group(2) != null ? num(m.group(2)) : m.group(3) != null ? num(m.group(3)) : num(m.group(4));
            return y == Integer.MIN_VALUE ? null : quarter(y, q);
        }));
        RULES.add(new Entry("(?:q([1-4])|([1-4])q)\\s?(?:of\\s)?(last year|this year|[0-9]{4})", (m, t) -> {
            int y = yearWord(m.group(3), t);
            return y == Integer.MIN_VALUE ? null : quarter(y, num(m.group(1) != null ? m.group(1) : m.group(2)));
        }));
        RULES.add(new Entry(YEAR_W + "\\s?(?:的|の)?\\s?(上半年|下半年|上半期|下半期|前半|後半)", (m, t) -> {
            int y = yearWord(m.group(1), t);
            return y == Integer.MIN_VALUE ? null : half(y, m.group(2).matches("上半年|上半期|前半") ? 1 : 2);
        }));
        RULES.add(new Entry(YEAR_W + "\\s?(?:的|の)?\\s?(年底|年末|年終|年终|年尾|年初|年頭|年始)", (m, t) -> {
            int y = yearWord(m.group(1), t);
            if (y == Integer.MIN_VALUE) {
                return null;
            }
            return m.group(2).matches("年初|年頭|年始") ? new LocalDate[] { LocalDate.of(y, 1, 1), LocalDate.of(y, 1, 31) }
                : new LocalDate[] { LocalDate.of(y, 12, 1), LocalDate.of(y, 12, 31) };
        }));
        RULES.add(new Entry("(end|beginning|start) of (last|this) year", (m, t) -> {
            int y = m.group(2).equals("last") ? t.getYear() - 1 : t.getYear();
            return m.group(1).equals("end") ? new LocalDate[] { LocalDate.of(y, 12, 1), LocalDate.of(y, 12, 31) }
                : new LocalDate[] { LocalDate.of(y, 1, 1), LocalDate.of(y, 1, 31) };
        }));
        RULES.add(new Entry(YEAR_W + "\\s?(?:的|の)?\\s?([0-9]{1,2}|十[一二]|[一二三四五六七八九十])\\s?月(?:份)?\\s?(?:的|の)?\\s?(初め|はじめ|初|頭|上旬|中旬|下旬|底|末)?(?!\\s?[0-9一二三四五六七八九十]{1,3}\\s?[日號号])", (m, t) -> {
            int y = yearWord(m.group(1), t);
            int mo = num(m.group(2));
            if (y == Integer.MIN_VALUE || mo < 1 || mo > 12) {
                return null;
            }
            LocalDate[] r = monthOf(y, mo);
            int p = partOf(m.group(3));
            return p == 0 ? r : part(r, p);
        }));
        RULES.add(new Entry("(early|mid|late|beginning of|end of)?\\s?(?<![a-z])" + MONTH_EN + "\\.?\\s?(?:of\\s)?(last year|this year|[0-9]{4})", (m, t) -> {
            int y = yearWord(m.group(3), t);
            int mo = month(m.group(2));
            if (y == Integer.MIN_VALUE || mo < 1) {
                return null;
            }
            LocalDate[] r = monthOf(y, mo);
            int p = partOf(m.group(1));
            return p == 0 ? r : part(r, p);
        }));
        RULES.add(new Entry("(?<![a-z])" + MONTH_EN + "\\.?\\s?(?:of\\s)?(last year|this year)", (m, t) -> {
            int y = yearWord(m.group(2), t);
            int mo = month(m.group(1));
            return y == Integer.MIN_VALUE || mo < 1 ? null : monthOf(y, mo);
        }));
        // 1.2.0: halves of a week or a month, the first N months or quarters of a year (前半 / 後半, 前三季, 前兩個月)
        RULES.add(new Entry("(上上(?:個|个)?(?:週|周|星期|禮拜|礼拜)|先々週|上(?:個|个)?(?:週|周|星期|禮拜|礼拜)|先週|這(?:個|个)?(?:週|周|星期|禮拜|礼拜)|这(?:个)?(?:周|星期|礼拜)|本週|本周|今週|last week|this week)"
            + "\\s?(?:的|の)?\\s?(前半|後半|后半|上半|下半)", (m, t) -> {
                String w = m.group(1);
                int back = w.startsWith("上上") || w.startsWith("先々") ? 2 : w.startsWith("上") || w.startsWith("先") || w.startsWith("last") ? 1 : 0;
                LocalDate[] wk = week(t, back);
                boolean first = m.group(2).startsWith("前") || m.group(2).startsWith("上");
                return first ? new LocalDate[] { wk[0], wk[0].plusDays(2) } : new LocalDate[] { wk[0].plusDays(3), wk[1] };
            }));
        RULES.add(new Entry("(上上(?:個|个)?月|先々月|上(?:個|个)?月|先月|這(?:個|个)?月|这(?:个)?月|本月|今月|last month|this month|([0-9]{1,2}|十[一二]|[一二三四五六七八九十])\\s?月)"
            + "\\s?(?:的|の)?\\s?(前半|後半|后半|上半|下半)", (m, t) -> {
                LocalDate[] mo;
                if (m.group(2) != null) {
                    mo = latestMonth(t, num(m.group(2)));
                } else {
                    String w = m.group(1);
                    mo = monthBack(t, w.startsWith("上上") || w.startsWith("先々") ? 2 : w.startsWith("上") || w.startsWith("先") || w.startsWith("last") ? 1 : 0, null);
                }
                if (mo == null) {
                    return null;
                }
                boolean first = m.group(3).startsWith("前") || m.group(3).startsWith("上");
                return first ? new LocalDate[] { mo[0], mo[0].plusDays(14) } : new LocalDate[] { mo[0].plusDays(15), mo[1] };
            }));
        RULES.add(new Entry(YEAR_W + "\\s?(?:的|の)?\\s?前\\s?([0-9]{1,2}|十[一二]|[一二兩两三四五六七八九十])\\s?(?:個|个|ヶ|か)?\\s?(月|季|四半期|季度)", (m, t) -> {
            int y = yearWord(m.group(1), t);   // with its year only (前兩個月 alone may mean "two months ago")
            int n = num(m.group(2));
            if (y == Integer.MIN_VALUE || n < 1) {
                return null;
            }
            int months = m.group(3).equals("月") ? n : n * 3;
            if (months > 12) {
                return null;
            }
            LocalDate f = LocalDate.of(y, 1, 1);
            return new LocalDate[] { f, f.plusMonths(months).minusDays(1) };
        }));
        // a quarter / half without a year
        RULES.add(new Entry("上上(?:一)?(?:個|个)?(?:季|季度)|前前四半期", (m, t) -> lastQuarter(t, 2)));
        RULES.add(new Entry("上(?:一)?(?:個|个)?(?:季|季度)(?!節)|前(?:一)?季|前四半期|先四半期|(?:last|previous|the last|the previous) quarter", (m, t) -> lastQuarter(t, 1)));
        RULES.add(new Entry("(?:這|这|本)(?:一)?(?:個|个)?(?:季|季度)(?!節)|今四半期|this quarter", (m, t) -> lastQuarter(t, 0)));
        RULES.add(new Entry("(?<![a-z0-9])q([1-4])(?![a-z0-9])|第\\s?([一二三四1-4])\\s?(?:季|四半期)|(?:the )?(first|second|third|fourth) quarter", (m, t) -> {
            int q = m.group(1) != null ? num(m.group(1)) : m.group(2) != null ? num(m.group(2))
                : List.of("first", "second", "third", "fourth").indexOf(m.group(3)) + 1;
            return latestQuarter(t, q);
        }));
        RULES.add(new Entry("上半年|上半期|上期(?!末)|(?:the )?first half(?: of the year)?|(?<![a-z0-9])h1(?![a-z0-9])", (m, t) -> {
            LocalDate[] r = half(t.getYear(), 1);
            return r;
        }));
        RULES.add(new Entry("下半年|下半期|下期(?!末)|(?:the )?second half(?: of the year)?|(?<![a-z0-9])h2(?![a-z0-9])", (m, t) -> {
            LocalDate[] r = half(t.getYear(), 2);
            return r[0].isAfter(t) ? half(t.getYear() - 1, 2) : r;
        }));
        // year end / start without a year: this year's when it has started, else last year's
        RULES.add(new Entry("年底|年末|年終|年终|年尾|(?:the )?end of the year|year[- ]end", (m, t) -> {
            LocalDate s = LocalDate.of(t.getYear(), 12, 1);
            int y = s.isAfter(t) ? t.getYear() - 1 : t.getYear();
            return new LocalDate[] { LocalDate.of(y, 12, 1), LocalDate.of(y, 12, 31) };
        }));
        RULES.add(new Entry("年初|年頭|年始|(?:the )?(?:beginning|start) of the year|early this year", (m, t) ->
            new LocalDate[] { LocalDate.of(t.getYear(), 1, 1), LocalDate.of(t.getYear(), 1, 31) }));
        // months
        RULES.add(new Entry("上上(?:個|个)?月|先々月|先先月|(?:the )?month before last", (m, t) -> monthBack(t, 2, null)));
        RULES.add(new Entry("(上(?:個|个)?月|先月|(?:last|previous|the last|the previous) month)\\s?(?:的|の)?\\s?(初め|はじめ|初|頭|上旬|中旬|下旬|底|末)?",
            (m, t) -> monthBack(t, 1, m.group(2))));
        RULES.add(new Entry("(early|mid|late|(?:the )?beginning of|(?:the )?start of|(?:the )?end of|middle of)\\s(last|previous|this|the) month", (m, t) ->
            monthBack(t, m.group(2).equals("last") || m.group(2).equals("previous") ? 1 : 0, m.group(1).replace("the ", ""))));
        RULES.add(new Entry("(這(?:個|个)?月|这(?:个)?月|本月|今月|this month)\\s?(?:的|の)?\\s?(初め|はじめ|初|頭|上旬|中旬|下旬|底|末)?", (m, t) -> monthBack(t, 0, m.group(2))));
        RULES.add(new Entry("([0-9]{1,2}|[一二兩两三四五六])\\s?(?:個|个|ヶ|か|カ|ケ)?\\s?月前|([0-9]{1,2}) months? ago", (m, t) ->
            monthBack(t, num(m.group(1) != null ? m.group(1) : m.group(2)), null)));
        RULES.add(new Entry("月初|月頭|月底|月末|上旬|中旬|下旬", (m, t) -> {
            LocalDate[] r = part(monthOf(t.getYear(), t.getMonthValue()), partOf(m.group().replace("月", "")));
            return r != null && r[0].isAfter(t) ? part(monthOf(t.minusMonths(1).getYear(), t.minusMonths(1).getMonthValue()), partOf(m.group().replace("月", ""))) : r;
        }));
        // a month without a year: 11月, 11月上旬, early november
        RULES.add(new Entry("(?<![0-9])([0-9]{1,2}|十[一二]|[一二三四五六七八九十])\\s?月(?:份)?\\s?(?:的|の)?\\s?(初め|はじめ|初|頭|上旬|中旬|下旬|底|末)?(?!\\s?[0-9一二三四五六七八九十]{1,3}\\s?[日號号])", (m, t) -> {
            LocalDate[] r = latestMonth(t, num(m.group(1)));
            int p = partOf(m.group(2));
            return p == 0 ? r : part(r, p);
        }));
        RULES.add(new Entry("(early|mid|late|beginning of|end of|in|during)\\s" + MONTH_EN + "(?![a-z'\u2019])", (m, t) -> {
            LocalDate[] r = latestMonth(t, month(m.group(2)));
            int p = partOf(m.group(1));
            return p == 0 ? r : part(r, p);
        }));
        // 1.2.1: a month written out on its own ("december invoices"): the latest one, this month included (the AI may
        // give the same month of last year); not may / march (words), not the short forms or Jan's (names)
        RULES.add(new Entry("(?<![a-z])(?<!last )(?<!next )(?<!previous )(?<!of )(january|february|april|june|july|august|september|october|november|december)(?![a-z'\u2019])", (m, t) ->
            latestMonth(t, month(m.group(1)))));
        // weeks and weekdays
        RULES.add(new Entry(LAST_WEEK + "\\s?(?:的|の)?\\s?(?:" + WD_ZH + "?" + WD_DAY_ZH + "|" + WD_JA + ")?", (m, t) -> weekOrDay(t, 2, m.group(1), m.group(2), null)));
        RULES.add(new Entry("([0-9]{1,2}|[一二兩两三四五六])\\s?(?:個|个)?(?:週|周|星期|禮拜|礼拜|週間)前|([0-9]{1,2}) weeks ago", (m, t) ->
            week(t, num(m.group(1) != null ? m.group(1) : m.group(2)))));
        RULES.add(new Entry("(?:上(?:個|个)?(?:週|周|星期|禮拜|礼拜)|先週|last (?:week|wk)|previous week|the week before)\\s?(?:的|の)?\\s?(?:" + WD_ZH + "?" + WD_DAY_ZH
            + "(?![0-9])|" + WD_JA + "|" + WD_EN + ")?", (m, t) -> weekOrDay(t, 1, m.group(1), m.group(2), m.group(3))));
        RULES.add(new Entry("last " + WD_EN, (m, t) -> weekOrDay(t, 1, null, null, m.group(1))));
        RULES.add(new Entry("(?:這(?:個|个)?(?:週|周|星期|禮拜|礼拜)|这(?:个)?(?:周|星期|礼拜)|本週|本周|今週|this (?:week|wk))\\s?(?:的|の)?\\s?(?:" + WD_ZH + "?"
            + WD_DAY_ZH + "(?![0-9])|" + WD_JA + "|" + WD_EN + ")?", (m, t) -> weekOrDay(t, 0, m.group(1), m.group(2), m.group(3))));
        RULES.add(new Entry("this " + WD_EN, (m, t) -> weekOrDay(t, 0, null, null, m.group(1))));
        // days
        RULES.add(new Entry("大前天", (m, t) -> day(t.minusDays(3))));
        RULES.add(new Entry("前天|一昨日|おととい|おとつい|(?:the )?day before yesterday", (m, t) -> day(t.minusDays(2))));
        RULES.add(new Entry("昨天|昨日|yesterday", (m, t) -> day(t.minusDays(1))));
        RULES.add(new Entry("今天|今日|本日|today", (m, t) -> day(t)));
        RULES.add(new Entry("(?:最近|過去|过去|近|這|这|ここ|直近|過去の|この|the past|past|the last|last)\\s?" + NUM + "\\s?(?:天|日間|日|days?)", (m, t) -> {
            int n = num(m.group(1));
            return n < 1 ? null : new LocalDate[] { t.minusDays(n), t };
        }));
        RULES.add(new Entry("(?:這|这)(?:兩|两|幾|几)天|(?:the )?(?:last|past) (?:couple|couple of|few) days|ここ数日|この数日", (m, t) ->
            new LocalDate[] { t.minusDays(m.group().contains("幾") || m.group().contains("几") || m.group().contains("few") || m.group().contains("数") ? 3 : 2), t }));
        RULES.add(new Entry("(?:最近|過去|过去|近|這|这|ここ|直近|この|the past|past|the last|last)\\s?" + NUM + "\\s?(?:個|个)?\\s?(?:週|周|星期|禮拜|礼拜|週間|weeks?)", (m, t) -> {
            int n = num(m.group(1));
            return n < 1 ? null : new LocalDate[] { t.minusWeeks(n), t };
        }));
        RULES.add(new Entry("(?:the )?past week|(?:過去|过去|最近)(?:一|1)?(?:週|周|星期|禮拜)", (m, t) -> new LocalDate[] { t.minusWeeks(1), t }));
        RULES.add(new Entry("(?:最近|過去|过去|近|ここ|直近|この|the past|past|the last|last)\\s?" + NUM + "\\s?(?:個|个|ヶ|か|カ)?\\s?(?:月|か月|ヶ月|months?)(?!前)", (m, t) -> {
            int n = num(m.group(1));
            return n < 1 ? null : new LocalDate[] { t.minusMonths(n), t };
        }));
        RULES.add(new Entry("(?<![0-9])([0-9]{1,2}|[一二兩两三四五六七八九十])\\s?(?:天|日)前|([0-9]{1,2}) days? ago|(two|three|four|five) days ago", (m, t) -> {
            int n = m.group(1) != null ? num(m.group(1)) : m.group(2) != null ? num(m.group(2))
                : List.of("two", "three", "four", "five").indexOf(m.group(3)) + 2;
            return n < 1 ? null : day(t.minusDays(n));
        }));
        // a bare weekday: the latest such day up to today (週一開會, monday's meeting, 月曜の会議)
        RULES.add(new Entry("(?<![上這这本今先])(?:週|周|星期|禮拜|礼拜)([一二三四五六日天])|(?<![上先今])" + WD_JA + "|(?<![a-z])" + WD_EN + "(?!\\s(?:to|-))", (m, t) -> {
            DayOfWeek d = weekday(m.group(1), m.group(2), m.group(3));
            return d == null ? null : day(t.with(TemporalAdjusters.previousOrSame(d)));
        }));
        // years
        RULES.add(new Entry("前年(?!度)|一昨年|(?:the )?year before last", (m, t) -> year(t.getYear() - 2)));
        RULES.add(new Entry("去年|昨年|last year|previous year", (m, t) -> year(t.getYear() - 1)));
        RULES.add(new Entry("今年|本年|this year", (m, t) -> year(t.getYear())));
        RULES.add(new Entry("(?<![0-9])((?:19|20)[0-9]{2})\\s?年(?!度)|(?:in|during|of|from) ((?:19|20)[0-9]{2})(?![0-9])", (m, t) ->
            year(num4(m.group(1) != null ? m.group(1) : m.group(2)))));
    }

    private static int num4(String s) {
        return s == null ? -1 : Integer.parseInt(s);
    }

    private static LocalDate[] safeDay(int y, int m, int d) {
        try {
            return day(LocalDate.of(y, m, d));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static LocalDate[] lastQuarter(LocalDate today, int back) {
        LocalDate d = today.minusMonths(3L * back);
        return quarter(d.getYear(), d.get(IsoFields.QUARTER_OF_YEAR));
    }

    private static LocalDate[] monthBack(LocalDate today, int back, String suffix) {
        if (back < 0 || back > 24) {
            return null;
        }
        LocalDate d = today.minusMonths(back);
        LocalDate[] r = monthOf(d.getYear(), d.getMonthValue());
        int p = partOf(suffix);
        if (p == 0) {
            return r;
        }
        LocalDate[] pr = part(r, p);
        if (back == 0 && pr[0].isAfter(today)) {
            return part(monthOf(today.minusMonths(1).getYear(), today.minusMonths(1).getMonthValue()), p);   // 月底 on the 5th: last month's
        }
        return pr;
    }

    private static LocalDate[] weekOrDay(LocalDate today, int back, String zhDay, String jaDay, String enDay) {
        LocalDate[] w = week(today, back);
        DayOfWeek d = weekday(zhDay, jaDay, enDay);
        return d == null ? w : day(w[0].plusDays(d.getValue() - 1));
    }

    // ---------------------------------------------------------------- the sentence

    static String normalise(String s) {
        String t = Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return t.length() > MAX_INPUT ? t.substring(0, MAX_INPUT) : t;
    }

    /** every expression found, in sentence order; where matches overlap, the longest wins (then the earlier rule) */
    static List<Range> all(String sentence, LocalDate today) {
        String s = normalise(sentence);
        List<Object[]> cands = new ArrayList<>();   // {start, end, rule index, range}
        for (int ri = 0; ri < RULES.size() && cands.size() < 200; ri++) {
            Matcher m = RULES.get(ri).p.matcher(s);
            int n = 0;
            while (m.find() && n++ < 20) {
                if (m.end() <= m.start()) {
                    continue;
                }
                LocalDate[] r;
                try {
                    r = RULES.get(ri).r.apply(m, today);
                } catch (RuntimeException ex) {
                    r = null;
                }
                if (r == null || r[0] == null || r[1] == null || r[1].isBefore(r[0])) {
                    continue;
                }
                int st = m.start(), en = m.end();
                while (en > st && Character.isWhitespace(s.charAt(en - 1))) {
                    en--;   // 1.2.0: the expression ends at its last word (the binding words after it are looked at next)
                }
                while (st < en && Character.isWhitespace(s.charAt(st))) {
                    st++;
                }
                cands.add(new Object[] { st, en, ri, new Range(r[0], r[1], st, en, m.group().trim()) });
            }
        }
        cands.sort((a, b) -> {
            int la = (int) a[1] - (int) a[0], lb = (int) b[1] - (int) b[0];
            return la != lb ? Integer.compare(lb, la) : Integer.compare((int) a[2], (int) b[2]);
        });
        boolean[] used = new boolean[s.length() + 1];
        List<Range> found = new ArrayList<>();
        for (Object[] c : cands) {
            int st = (int) c[0], en = (int) c[1];
            if (overlaps(used, st, en)) {
                continue;
            }
            for (int i = st; i < en; i++) {
                used[i] = true;
            }
            found.add((Range) c[3]);
            if (found.size() > 8) {
                break;
            }
        }
        found.sort((a, b) -> Integer.compare(a.start, b.start));
        return found;
    }

    private static boolean overlaps(boolean[] used, int start, int end) {
        for (int i = start; i < end; i++) {
            if (used[i]) {
                return true;
            }
        }
        return false;
    }

    private static final Pattern RANGE_JOIN = Pattern.compile("^\\s{0,3}(?:到|至|~|〜|～|-|–|—|から|to|through|until|till)\\s{0,3}$");

    /**
     * The date range the sentence names: one expression, or two joined as a range (上個月到這週, from march to may); null
     * when there is none, or several that do not form one range.
     */
    static Range resolve(String sentence, LocalDate today) {
        List<Range> r = all(sentence, today);
        if (r.size() == 1) {
            return r.get(0);
        }
        if (r.size() == 2) {
            String s = normalise(sentence);
            Range a = r.get(0), b = r.get(1);
            if (RANGE_JOIN.matcher(s.substring(a.end, b.start)).matches() && !b.before.isBefore(a.after)) {
                return new Range(a.after, b.before, a.start, b.end, a.expr + " .. " + b.expr);
            }
            if (a.after.equals(b.after) && a.before.equals(b.before)) {
                return a;   // the same range said twice
            }
        }
        return null;
    }

    /** a search word that is only a date expression (上個月, 月初, Q4, last month, 2025年): left out when dates are set */
    static boolean isDateWord(String w) {
        if (w == null || w.isEmpty() || w.length() > 30) {
            return false;
        }
        String s = normalise(w).replaceAll("[\\s的の]+", "");
        if (s.isEmpty()) {
            return false;
        }
        if (EXTRA_DATE_WORDS.contains(s) || FIRST_N.matcher(s).matches() || FISCAL.matcher(s).matches()) {
            return true;
        }
        LocalDate any = LocalDate.of(2026, 6, 15);
        List<Range> r = all(w, any);
        if (r.size() != 1) {
            return false;
        }
        String norm = normalise(w);
        String rest = (norm.substring(0, r.get(0).start) + norm.substring(r.get(0).end)).replaceAll("[\\s的の]+", "");
        return rest.isEmpty() || PERIOD_WORDS.contains(rest) || SearchCriteria.stop(rest);
    }

    /** what may stand next to a date expression in one word and still be only a date (月初期間, 上個月的時候, last month period) */
    private static final java.util.Set<String> PERIOD_WORDS = java.util.Set.of("期間", "期间", "時期", "时期", "時候", "时候", "時", "间", "間", "頃",
        "ごろ", "period", "time", "timeframe", "期", "度", "分", "份");

    /** 1.2.1: a fiscal year as a word: 2025年度, 年度末, 今年度, 上半年度 (a date word, not a topic, when there are dates) */
    private static final Pattern FISCAL = Pattern.compile("^(?:(?:19|20)[0-9]{2}|今|本|去|前|昨|来|來|明|上|下|当|當)?年度(?:末|初|の?上半期|の?下半期|前半|後半|上半|下半)?$");

    /** 前三季, 前兩個月: a date word inside a concept (resolved only with its year) */
    private static final Pattern FIRST_N = Pattern.compile("^前(?:[0-9]{1,2}|十[一二]|[一二兩两三四五六七八九十])(?:個|个|ヶ|か)?(?:月|季|四半期|季度)$");

    private static final java.util.Set<String> EXTRA_DATE_WORDS = java.util.Set.of("quarter", "fourthquarter", "lastquarter", "yearend",
        "endofyear", "endoflastyear", "beginningofmonth", "endofmonth", "monthend", "firsthalf", "secondhalf", "h1", "h2", "q1", "q2", "q3", "q4",
        "季度", "季", "上旬", "中旬", "下旬", "月初", "月底", "月末", "年底", "年末", "年初", "四半期", "前半", "後半", "上期", "下期");

    /** for tests: the rule table size */
    static int rules() {
        return RULES.size();
    }

    /** for tests */
    static Map<String, String> describe(String sentence, LocalDate today) {
        Range r = resolve(sentence, today);
        return r == null ? Map.of() : Map.of("after", r.after.toString(), "before", r.before.toString(), "expr", r.expr);
    }
}
