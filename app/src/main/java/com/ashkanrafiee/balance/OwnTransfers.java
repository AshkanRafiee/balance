package com.ashkanrafiee.balance;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.CancellationSignal;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import android.util.Log;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** User-confirmed links between two booked bank movements; never writes the movements themselves. */
final class OwnTransfers {
    static final int MAX_LINKS = 4096;
    private static final int MAX_REMOVED = 4096;
    private static final int MAX_FIELD_CHARS = 128;
    private static final int CANDIDATE_PAGE_SIZE = 256;
    // Eight text fields may each expand sixfold in JSON, plus syntax and reader lookahead.
    static final int MAX_LINK_RECORD_CHARS = 8 * MAX_FIELD_CHARS * 6 + 2048;
    private static final String PAYLOAD = "own_transfers_v1";
    private static final String REVISION = "own_transfers_revision";
    private static final Pattern INTEGER = Pattern.compile("-?(0|[1-9][0-9]*)");

    private OwnTransfers() {}

    static final class Snapshot {
        static final Snapshot EMPTY = new Snapshot(Collections.emptyMap(), true);
        private static final Snapshot UNAVAILABLE = new Snapshot(Collections.emptyMap(), false);
        private final Map<Leg, Transaction> counterparts;
        final boolean available;

        private Snapshot(Map<Leg, Transaction> counterparts, boolean available) {
            this.counterparts = Collections.unmodifiableMap(counterparts);
            this.available = available;
        }

        boolean isEmpty() {
            return counterparts.isEmpty();
        }

        Transaction counterpart(Transaction transaction) {
            return counterparts.isEmpty() || !isEligible(transaction) ? null
                : counterparts.get(new Leg(transaction));
        }
    }

    static String revision(Context context) {
        synchronized (BalanceData.class) {
            // An opaque token commits with the ciphertext, so cache checks need no decryption.
            try {
                return DataGeneration.dataPrefs(context).getString(REVISION, null);
            } catch (ClassCastException malformed) {
                return null;
            }
        }
    }

    static void clearFrom(SharedPreferences.Editor editor) {
        editor.remove(PAYLOAD).remove(REVISION);
    }

    static Snapshot snapshot(Context context) {
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            try {
                State state = read(DataGeneration.dataPrefs(context));
                if (state.links.isEmpty()) return Snapshot.EMPTY;
                Matches matches = new Matches();
                matches.watch(state.links);
                matches.scan(context);
                Map<Leg, Transaction> counterparts = new HashMap<>();
                for (Pair pair : validPairs(state.links, matches).values()) {
                    counterparts.put(new Leg(pair.withdrawal), pair.deposit);
                    counterparts.put(new Leg(pair.deposit), pair.withdrawal);
                }
                return counterparts.isEmpty() ? Snapshot.EMPTY : new Snapshot(counterparts, true);
            } catch (Exception unreadable) {
                // Optional classification must never hide booked movements from the totals.
                Log.w("BalanceOwnTransfers", "Own transfer links could not be read");
                return Snapshot.UNAVAILABLE;
            }
        }
    }

    static boolean isEligible(Transaction transaction) {
        return transaction != null && transaction.amount != 0 && transaction.amount != Long.MIN_VALUE
            && bankSlot(transaction.bank, transaction.account)
            && (qualifiedSignature(transaction.sig) || text(transaction.content));
    }

    static List<Transaction> candidates(Context context, Transaction transaction) throws Exception {
        return candidates(context, transaction, new CancellationSignal());
    }

    static List<Transaction> candidates(Context context, Transaction transaction, CancellationSignal cancel)
            throws Exception {
        if (!isEligible(transaction)) return Collections.emptyList();
        Leg anchor = new Leg(transaction);
        synchronized (BalanceData.class) {
            cancel.throwIfCanceled();
            BalanceData.ensureResetComplete(context);
            State state = read(DataGeneration.dataPrefs(context));
            Matches matches = new Matches();
            matches.watch(state.links);
            matches.watch(anchor);
            List<Transaction> candidates = new ArrayList<>();
            TransactionStore.forEach(context, CANDIDATE_PAGE_SIZE, row -> {
                cancel.throwIfCanceled();
                if (!isEligible(row)) return;
                Leg leg = new Leg(row);
                if (anchor.opposite(leg)) {
                    matches.watch(leg);
                    candidates.add(row);
                }
                matches.observe(leg, row);
            });
            Transaction current = matches.exact(anchor);
            cancel.throwIfCanceled();
            if (current == null) return Collections.emptyList();
            Set<Transaction> occupied = occupied(state.links, matches, false);
            if (occupied.contains(current)) return Collections.emptyList();
            candidates.removeIf(row -> occupied.contains(row) || matches.exact(new Leg(row)) != row);
            candidates.sort(Comparator
                .comparingLong((Transaction row) -> BalanceData.dateDistance(current.date, row.date))
                .thenComparing(Comparator.comparingLong((Transaction row) -> row.date).reversed()));
            return candidates;
        }
    }

    static Undo link(Context context, Transaction first, Transaction second) throws Exception {
        Link requested = Link.from(first, second);
        if (requested == null) return null;
        Undo undo;
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            SharedPreferences prefs = DataGeneration.dataPrefs(context);
            State previous = read(prefs);
            State state = previous.copy();
            Matches matches = matchCurrent(context, state, requested);
            Pair pair = new Pair(matches.exact(requested.withdrawal), matches.exact(requested.deposit));
            if (!pair.complete()) return null;
            Set<Transaction> occupied = occupied(state.links, matches, false);
            if (occupied.contains(pair.withdrawal) || occupied.contains(pair.deposit)) return null;

            // A user can replace a stale pair explicitly. Record its removal so a later restore
            // cannot bring it back and claim the row again if its missing counterpart reappears.
            for (Iterator<Link> iterator = state.links.iterator(); iterator.hasNext();) {
                Link stored = iterator.next();
                if (!matches.resolve(stored).overlaps(pair)) continue;
                iterator.remove();
                state.rememberRemoval(stored);
            }
            if (state.links.size() == MAX_LINKS) throw new IOException("Too many own transfer links");
            state.removed.removeIf(stored -> matches.resolve(stored).same(pair));
            state.links.add(requested);
            undo = new Undo(write(prefs, state), requested, previous);
        }
        BalanceData.notifyHistoryChanged();
        return undo;
    }

    /** Undo the exact link operation, even if a rescan has moved or removed one of the rows. */
    static boolean undo(Context context, Undo undo) throws Exception {
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            SharedPreferences prefs = DataGeneration.dataPrefs(context);
            if (!undo.revision.equals(prefs.getString(REVISION, null))) return false;
            State before = undo.before.copy();
            before.rememberRemoval(undo.added);
            write(prefs, before);
        }
        BalanceData.notifyHistoryChanged();
        return true;
    }

    static final class Undo {
        private final String revision;
        private final Link added;
        private final State before;

        private Undo(String revision, Link added, State before) {
            this.revision = revision;
            this.added = added;
            this.before = before;
        }
    }

    static boolean unlink(Context context, Transaction first, Transaction second) throws Exception {
        Link requested = Link.from(first, second);
        if (requested == null) return false;
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            SharedPreferences prefs = DataGeneration.dataPrefs(context);
            State state = read(prefs);
            Matches matches = matchCurrent(context, state, requested);
            Pair pair = new Pair(matches.exact(requested.withdrawal), matches.exact(requested.deposit));
            if (!pair.complete()) return false;

            boolean changed = false;
            for (Iterator<Link> iterator = state.links.iterator(); iterator.hasNext();) {
                Link stored = iterator.next();
                if (!matches.resolve(stored).same(pair)) continue;
                iterator.remove();
                state.rememberRemoval(stored);
                changed = true;
            }
            if (!changed) return false;
            state.rememberRemoval(requested);
            write(prefs, state);
        }
        BalanceData.notifyHistoryChanged();
        return true;
    }

    /** Writes the optional links field into the open secure backup object. */
    static void writeBackup(Context context, JsonWriter json) throws Exception {
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            State state = read(DataGeneration.dataPrefs(context));
            if (state.links.isEmpty()) return;
            Matches matches = new Matches();
            matches.watch(state.links);
            matches.scan(context);
            Set<Link> valid = validPairs(state.links, matches).keySet();
            if (valid.isEmpty()) return;
            json.name("ownTransfers");
            writeLinks(json, valid);
        }
    }

    static Link readBackupLink(JsonReader json) throws IOException {
        Leg withdrawal = null;
        Leg deposit = null;
        json.beginObject();
        while (json.hasNext()) {
            String field = json.nextName();
            if ("withdrawal".equals(field) && withdrawal == null) withdrawal = readLeg(json);
            else if ("deposit".equals(field) && deposit == null) deposit = readLeg(json);
            else throw invalid();
        }
        json.endObject();
        if (withdrawal == null || deposit == null || withdrawal.amount >= 0
                || !withdrawal.opposite(deposit)) throw invalid();
        return new Link(withdrawal, deposit);
    }

    static boolean mergeBackup(Context context, List<Link> incoming) throws Exception {
        if (incoming.isEmpty()) return false;
        if (incoming.size() > MAX_LINKS) throw invalid();
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            SharedPreferences prefs = DataGeneration.dataPrefs(context);
            State state = read(prefs);
            Matches matches = new Matches();
            matches.watch(incoming);
            matches.watch(state.links);
            matches.watch(state.removed);
            matches.scan(context);
            Set<Transaction> occupied = occupied(state.links, matches, true);
            Set<Pair> removed = new HashSet<>();
            for (Link link : state.removed) {
                Pair pair = matches.resolve(link);
                if (pair.complete()) removed.add(pair);
            }

            Map<Pair, Link> accepted = new LinkedHashMap<>();
            for (Link link : incoming) {
                Pair pair = matches.resolve(link);
                if (pair.complete()) accepted.putIfAbsent(pair, link);
            }
            Map<Transaction, Integer> counts = counts(accepted.keySet());
            boolean changed = false;
            for (Map.Entry<Pair, Link> entry : accepted.entrySet()) {
                Pair pair = entry.getKey();
                Link link = entry.getValue();
                if (pair.unique(counts) && !occupied.contains(pair.withdrawal)
                        && !occupied.contains(pair.deposit) && !removed.contains(pair)
                        && !state.removed.contains(link)) {
                    changed |= state.links.add(link);
                }
            }
            if (state.links.size() > MAX_LINKS) throw new IOException("Too many own transfer links");
            if (changed) write(prefs, state);
            return changed;
        }
    }

    private static Matches matchCurrent(Context context, State state, Link requested) throws Exception {
        Matches matches = new Matches();
        matches.watch(requested.withdrawal);
        matches.watch(requested.deposit);
        matches.watch(state.links);
        matches.watch(state.removed);
        matches.scan(context);
        return matches;
    }

    private static Set<Transaction> occupied(Collection<Link> links, Matches matches,
            boolean keepPartialClaims) {
        Set<Transaction> occupied = new HashSet<>();
        for (Link link : links) {
            Pair pair = matches.resolve(link);
            if (!keepPartialClaims && !pair.complete()) continue;
            if (pair.withdrawal != null) occupied.add(pair.withdrawal);
            if (pair.deposit != null) occupied.add(pair.deposit);
        }
        return occupied;
    }

    private static Map<Link, Pair> validPairs(Collection<Link> links, Matches matches) {
        Map<Link, Pair> pairs = new LinkedHashMap<>();
        for (Link link : links) {
            Pair pair = matches.resolve(link);
            if (pair.complete()) pairs.put(link, pair);
        }
        Map<Transaction, Integer> counts = counts(pairs.values());
        pairs.values().removeIf(pair -> !pair.unique(counts));
        return pairs;
    }

    private static Map<Transaction, Integer> counts(Collection<Pair> pairs) {
        Map<Transaction, Integer> counts = new HashMap<>();
        for (Pair pair : pairs) {
            counts.merge(pair.withdrawal, 1, Integer::sum);
            counts.merge(pair.deposit, 1, Integer::sum);
        }
        return counts;
    }

    /** Holds only rows relevant to a link or candidate, not a history-sized index. */
    private static final class Matches {
        private final Map<Leg, Match> index = new HashMap<>();

        void watch(Collection<Link> links) {
            for (Link link : links) {
                watch(link.withdrawal);
                watch(link.deposit);
            }
        }

        void watch(Leg leg) {
            if (leg.sig != null) index.computeIfAbsent(leg.bySignature(), key -> new Match());
            if (leg.content != null) index.computeIfAbsent(leg.byContent(), key -> new Match());
        }

        void scan(Context context) throws Exception {
            List<TransactionStore.EventIdentity> references = new ArrayList<>(index.size());
            for (Leg key : index.keySet()) {
                references.add(new TransactionStore.EventIdentity(key.sig, key.date, key.content));
            }
            TransactionStore.forEachEventCandidate(context, references, row -> {
                if (isEligible(row)) observe(new Leg(row), row);
            });
        }

        void observe(Leg leg, Transaction row) {
            if (leg.sig != null) observe(index.get(leg.bySignature()), row);
            if (leg.content != null) observe(index.get(leg.byContent()), row);
        }

        private void observe(Match match, Transaction row) {
            if (match == null || match.ambiguous) return;
            if (match.row == null) match.row = row;
            else {
                match.row = null;
                match.ambiguous = true;
            }
        }

        Transaction exact(Leg expected) {
            Transaction row = resolve(expected);
            return row != null && expected.equals(new Leg(row)) ? row : null;
        }

        Pair resolve(Link link) {
            return new Pair(resolve(link.withdrawal), resolve(link.deposit));
        }

        private Transaction resolve(Leg leg) {
            Match signature = leg.sig == null ? Match.EMPTY : index.get(leg.bySignature());
            Match content = leg.content == null ? Match.EMPTY : index.get(leg.byContent());
            if (signature.ambiguous || content.ambiguous) return null;
            Transaction row = signature.row;
            if (row == null) return content.row;
            if (content.row != null && content.row != row) return null;
            if (leg.content != null && !leg.content.equals(row.content))
                return null;
            return row;
        }
    }

    private static final class Match {
        static final Match EMPTY = new Match();
        Transaction row;
        boolean ambiguous;
    }

    private static final class Pair {
        final Transaction withdrawal;
        final Transaction deposit;

        Pair(Transaction withdrawal, Transaction deposit) {
            this.withdrawal = withdrawal;
            this.deposit = deposit;
        }

        boolean complete() {
            return withdrawal != null && deposit != null;
        }

        boolean overlaps(Pair completePair) {
            return withdrawal == completePair.withdrawal || withdrawal == completePair.deposit
                || deposit == completePair.withdrawal || deposit == completePair.deposit;
        }

        boolean same(Pair other) {
            return withdrawal == other.withdrawal && deposit == other.deposit;
        }

        boolean unique(Map<Transaction, Integer> counts) {
            return counts.get(withdrawal) == 1 && counts.get(deposit) == 1;
        }

        @Override public boolean equals(Object value) {
            return value instanceof Pair && same((Pair) value);
        }

        @Override public int hashCode() {
            return Objects.hash(withdrawal, deposit);
        }
    }

    static final class Link {
        private final Leg withdrawal;
        private final Leg deposit;

        private Link(Leg withdrawal, Leg deposit) {
            this.withdrawal = withdrawal;
            this.deposit = deposit;
        }

        private static Link from(Transaction first, Transaction second) {
            if (!isEligible(first) || !isEligible(second)) return null;
            Leg a = new Leg(first);
            Leg b = new Leg(second);
            if (!a.opposite(b)) return null;
            return a.amount < 0 ? new Link(a, b) : new Link(b, a);
        }

        @Override public boolean equals(Object value) {
            if (!(value instanceof Link)) return false;
            Link other = (Link) value;
            return withdrawal.equals(other.withdrawal) && deposit.equals(other.deposit);
        }

        @Override public int hashCode() {
            return Objects.hash(withdrawal, deposit);
        }
    }

    /**
     * An exact event signature or an exact content digest scoped to the same bank, account, date and
     * amount. A digest can survive a reparse, but identical text on a different day cannot take a
     * stale link. Balances are ancillary; the old bank/account/date/amount tuple alone is not proof.
     */
    private static final class Leg {
        final String bank;
        final String account;
        final long date;
        final long amount;
        final String sig;
        final String content;

        Leg(Transaction row) {
            this(row.bank, DottedAccountMigration.account(row.bank, row.account), row.date, row.amount,
                text(row.sig) ? row.sig : null, text(row.content) ? row.content : null);
        }

        Leg(String bank, String account, long date, long amount, String sig, String content) {
            this.bank = bank;
            this.account = account;
            this.date = date;
            this.amount = amount;
            this.sig = sig;
            this.content = content;
        }

        Leg bySignature() {
            return content == null ? this : new Leg(bank, account, date, amount, sig, null);
        }

        Leg byContent() {
            return sig == null ? this : new Leg(bank, account, date, amount, null, content);
        }

        boolean opposite(Leg other) {
            // Different banks establish separate endpoints even if one SMS omits its account.
            // Within one bank both account numbers must distinguish the endpoints.
            return amount == -other.amount && (!bank.equals(other.bank)
                || (account != null && other.account != null && !account.equals(other.account)));
        }

        @Override public boolean equals(Object value) {
            if (!(value instanceof Leg)) return false;
            Leg other = (Leg) value;
            return date == other.date && amount == other.amount && bank.equals(other.bank)
                && Objects.equals(account, other.account) && Objects.equals(sig, other.sig)
                && Objects.equals(content, other.content);
        }

        @Override public int hashCode() {
            return Objects.hash(bank, account, date, amount, sig, content);
        }
    }

    private static final class State {
        final Set<Link> links;
        final Set<Link> removed;

        State(Set<Link> links, Set<Link> removed) {
            this.links = links;
            this.removed = removed;
        }

        State copy() {
            return new State(new LinkedHashSet<>(links), new LinkedHashSet<>(removed));
        }

        void rememberRemoval(Link link) {
            removed.remove(link);
            removed.add(link);
            if (removed.size() <= MAX_REMOVED) return;
            // Preserve the most recent removals without accumulating history-sized preferences.
            Iterator<Link> oldest = removed.iterator();
            oldest.next();
            oldest.remove();
        }
    }

    private static State read(SharedPreferences prefs) throws Exception {
        String encrypted = prefs.getString(PAYLOAD, null);
        if (encrypted == null) return new State(new LinkedHashSet<>(), new LinkedHashSet<>());
        String plain = BalanceData.decryptStorePayload(encrypted);
        try (JsonReader json = new JsonReader(new StringReader(plain))) {
            Set<Link> links = null;
            Set<Link> removed = null;
            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                if ("links".equals(field) && links == null) links = readLinks(json, MAX_LINKS);
                else if ("removed".equals(field) && removed == null) removed = readLinks(json, MAX_REMOVED);
                else throw invalid();
            }
            json.endObject();
            if (links == null || removed == null || json.peek() != JsonToken.END_DOCUMENT
                    || !Collections.disjoint(links, removed))
                throw invalid();
            return new State(links, removed);
        }
    }

    private static Set<Link> readLinks(JsonReader json, int limit) throws IOException {
        Set<Link> links = new LinkedHashSet<>();
        json.beginArray();
        while (json.hasNext()) {
            if (links.size() == limit || !links.add(readBackupLink(json))) throw invalid();
        }
        json.endArray();
        return links;
    }

    private static String write(SharedPreferences prefs, State state) throws Exception {
        if (state.links.size() > MAX_LINKS || state.removed.size() > MAX_REMOVED
                || !Collections.disjoint(state.links, state.removed)) throw invalid();
        StringWriter plain = new StringWriter();
        try (JsonWriter json = new JsonWriter(plain)) {
            json.beginObject();
            json.name("links");
            writeLinks(json, state.links);
            json.name("removed");
            writeLinks(json, state.removed);
            json.endObject();
        }
        String encrypted = BalanceData.encryptStorePayload(plain.toString());
        String previous = prefs.getString(PAYLOAD, null);
        String previousRevision = prefs.getString(REVISION, null);
        String next = UUID.randomUUID().toString();
        if (prefs.edit().putString(PAYLOAD, encrypted)
                .putString(REVISION, next).commit()) return next;

        // SharedPreferences changes its in-memory values before finishing disk I/O.
        if (!prefs.edit().putString(PAYLOAD, previous).putString(REVISION, previousRevision).commit())
            throw new IOException("Own transfer links could not be saved or rolled back");
        throw new IOException("Own transfer links could not be saved");
    }

    private static void writeLinks(JsonWriter json, Collection<Link> links) throws IOException {
        json.beginArray();
        for (Link link : links) writeLink(json, link);
        json.endArray();
    }

    private static void writeLink(JsonWriter json, Link link) throws IOException {
        json.beginObject();
        json.name("withdrawal");
        writeLeg(json, link.withdrawal);
        json.name("deposit");
        writeLeg(json, link.deposit);
        json.endObject();
    }

    private static void writeLeg(JsonWriter json, Leg leg) throws IOException {
        json.beginObject();
        json.name("bank").value(leg.bank);
        if (leg.account != null) json.name("account").value(leg.account);
        json.name("date").value(leg.date);
        json.name("amount").value(leg.amount);
        if (leg.sig != null) json.name("sig").value(leg.sig);
        if (leg.content != null) json.name("content").value(leg.content);
        json.endObject();
    }

    private static Leg readLeg(JsonReader json) throws IOException {
        String bank = null, account = null, sig = null, content = null;
        Long date = null, amount = null;
        Set<String> seen = new HashSet<>();
        json.beginObject();
        while (json.hasNext()) {
            String field = json.nextName();
            if (!seen.add(field)) throw invalid();
            switch (field) {
                case "bank": bank = string(json); break;
                case "account": account = string(json); break;
                case "date": date = number(json); break;
                case "amount": amount = number(json); break;
                case "sig": sig = string(json); break;
                case "content": content = string(json); break;
                default: throw invalid();
            }
        }
        json.endObject();
        if (!bankSlot(bank, account) || date == null || amount == null
                || amount == 0 || amount == Long.MIN_VALUE || (!qualifiedSignature(sig) && content == null))
            throw invalid();
        return new Leg(bank, DottedAccountMigration.account(bank, account), date, amount, sig, content);
    }

    private static String string(JsonReader json) throws IOException {
        if (json.peek() != JsonToken.STRING) throw invalid();
        String value = json.nextString();
        if (!text(value)) throw invalid();
        return value;
    }

    private static long number(JsonReader json) throws IOException {
        if (json.peek() != JsonToken.NUMBER) throw invalid();
        String number = json.nextString();
        if (number.length() > 20 || !INTEGER.matcher(number).matches()) throw invalid();
        try {
            return Long.parseLong(number);
        } catch (NumberFormatException e) {
            throw invalid();
        }
    }

    private static boolean bankSlot(String bank, String account) {
        return text(bank) && !CashStore.KEY.equals(bank) && bank.indexOf('|') < 0
            && (account == null || (text(account) && account.indexOf('|') < 0));
    }

    private static boolean text(String value) {
        return value != null && value.length() <= MAX_FIELD_CHARS
            && !value.trim().isEmpty();
    }

    private static boolean qualifiedSignature(String value) {
        return text(value) && value.startsWith("e2:");
    }

    private static IOException invalid() {
        return new IOException("Invalid own transfer link data");
    }
}
