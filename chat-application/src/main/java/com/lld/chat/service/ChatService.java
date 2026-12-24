package com.lld.chat.service;

import com.lld.chat.event.ConversationEvent;
import com.lld.chat.event.DeliveryReceipt;
import com.lld.chat.event.MemberJoined;
import com.lld.chat.event.MemberLeft;
import com.lld.chat.event.MessageDeleted;
import com.lld.chat.event.MessageEdited;
import com.lld.chat.event.MessagePosted;
import com.lld.chat.event.ReadReceipt;
import com.lld.chat.event.ServerEvent;
import com.lld.chat.event.TypingIndicator;
import com.lld.chat.id.SnowflakeIdGenerator;
import com.lld.chat.model.ChatSettings;
import com.lld.chat.model.ConversationSummary;
import com.lld.chat.model.ConversationType;
import com.lld.chat.model.Message;
import com.lld.chat.model.MessagePage;
import com.lld.chat.model.ReceiptStatus;
import com.lld.chat.model.Role;
import com.lld.chat.model.User;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Chat backend facade.
 *
 * <p>Ordering: every conversation has an append-only log and a per-conversation lock; the lock assigns
 * gap-free sequence numbers, so all devices agree on one order. Delivery: events are pushed to connected
 * devices after the lock is released (at-least-once, possibly out of order); devices de-duplicate and
 * reorder by seq, fetch gaps with {@link #eventsAfter}, and catch up after being offline with {@link #sync}.
 */
public final class ChatService {

    private static final System.Logger LOG = System.getLogger(ChatService.class.getName());

    private final Clock clock;
    private final SnowflakeIdGenerator ids;
    private final OfflineNotifier notifier;
    private final ChatSettings settings;

    private final AtomicLong userSequence = new AtomicLong();
    private final AtomicLong deviceSequence = new AtomicLong();
    private final AtomicLong conversationSequence = new AtomicLong();

    private final Map<String, User> users = new ConcurrentHashMap<>();
    private final Map<String, Device> devices = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> devicesByUser = new ConcurrentHashMap<>();
    private final Map<String, Conversation> conversations = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> conversationsByUser = new ConcurrentHashMap<>();
    private final Map<String, String> directByPair = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> blocked = new ConcurrentHashMap<>();
    private final Map<String, Instant> mutedUntil = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastTyping = new ConcurrentHashMap<>();
    private final Map<String, Instant> lastSeen = new ConcurrentHashMap<>();

    public ChatService(Clock clock, SnowflakeIdGenerator ids, OfflineNotifier notifier, ChatSettings settings) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ids = Objects.requireNonNull(ids, "ids");
        this.notifier = Objects.requireNonNull(notifier, "notifier");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    // ------------------------------------------------------------------ users, devices, presence

    public User registerUser(String name) {
        User user = new User("u" + userSequence.incrementAndGet(), requireText(name, "name"));
        devicesByUser.put(user.id(), ConcurrentHashMap.newKeySet());
        conversationsByUser.put(user.id(), ConcurrentHashMap.newKeySet());
        users.put(user.id(), user);
        return user;
    }

    public User user(String userId) {
        User user = users.get(userId);
        if (user == null) {
            throw new ChatException("Unknown user " + userId);
        }
        return user;
    }

    /** A new device starts at "now" in every conversation; older messages come from {@link #history}. */
    public String registerDevice(String userId, String deviceName) {
        user(userId);
        Device device = new Device("d" + deviceSequence.incrementAndGet(), userId, requireText(deviceName, "deviceName"));
        for (Conversation c : conversationsOf(userId)) {
            withLock(c, () -> {
                Membership member = c.membership(userId);
                if (member != null) { // also for groups already left: nothing old is replayed to the new device
                    device.cursors.put(c.id, member.visibleUntil(c.lastSeq()));
                }
                return null;
            });
        }
        devices.put(device.id, device);
        devicesByUser.get(userId).add(device.id);
        return device.id;
    }

    public void connect(String userId, String deviceId, EventSink sink) {
        device(userId, deviceId).sink.set(Objects.requireNonNull(sink, "sink"));
    }

    /** Ends this connection. If the device has already reconnected, the newer connection stays. */
    public void disconnect(String userId, String deviceId, EventSink sink) {
        if (device(userId, deviceId).sink.compareAndSet(sink, null)) {
            recordLastSeenIfOffline(userId);
        }
    }

    public boolean isOnline(String userId) {
        user(userId);
        return devicesByUser.get(userId).stream().map(devices::get).anyMatch(d -> d.sink.get() != null);
    }

    public Optional<Instant> lastSeen(String userId) {
        return isOnline(userId) ? Optional.empty() : Optional.ofNullable(lastSeen.get(userId));
    }

    // ------------------------------------------------------------------ conversations and membership

    /** One direct conversation per pair, however many times or from which side it is requested. */
    public String createDirectConversation(String userA, String userB) {
        user(userA);
        user(userB);
        if (userA.equals(userB)) {
            throw new ChatException("A direct conversation needs two different users");
        }
        String pairKey = userA.compareTo(userB) < 0 ? userA + "|" + userB : userB + "|" + userA;
        List<ServerEvent> created = new ArrayList<>();
        String id = directByPair.computeIfAbsent(pairKey, key -> {
            Instant now = clock.instant();
            Conversation c = new Conversation(nextConversationId(), ConversationType.DIRECT, null, true, now);
            conversations.put(c.id, c);
            withLock(c, () -> {
                created.add(join(c, userA, Role.MEMBER, userA, now, true));
                created.add(join(c, userB, Role.MEMBER, userA, now, true));
                return null;
            });
            return c.id;
        });
        created.forEach(event -> broadcast(List.of(userA, userB), event));
        return id;
    }

    public String createGroup(String creatorId, String name, Collection<String> memberIds, boolean historyVisibleToNewMembers) {
        user(creatorId);
        requireText(name, "group name");
        Set<String> all = new LinkedHashSet<>();
        all.add(creatorId);
        for (String memberId : memberIds) {
            user(memberId);
            all.add(memberId);
        }
        if (all.size() > settings.maxGroupSize()) {
            throw new ChatException("A group can have at most " + settings.maxGroupSize() + " members");
        }
        Instant now = clock.instant();
        Conversation c = new Conversation(nextConversationId(), ConversationType.GROUP, name, historyVisibleToNewMembers, now);
        conversations.put(c.id, c);
        List<ServerEvent> created = withLock(c, () -> {
            List<ServerEvent> events = new ArrayList<>();
            for (String member : all) {
                events.add(join(c, member, member.equals(creatorId) ? Role.ADMIN : Role.MEMBER, creatorId, now, true));
            }
            return events;
        });
        created.forEach(event -> broadcast(all, event));
        return c.id;
    }

    public void addMember(String actorId, String conversationId, String userId) {
        user(userId);
        Conversation c = group(conversationId);
        List<String> recipients = new ArrayList<>();
        MemberJoined event = withLock(c, () -> {
            requireAdmin(c, actorId);
            if (c.activeMember(userId) != null) {
                return null; // already a member: adding again is a no-op
            }
            if (c.activeMembers().size() >= settings.maxGroupSize()) {
                throw new ChatException("A group can have at most " + settings.maxGroupSize() + " members");
            }
            MemberJoined joined = join(c, userId, Role.MEMBER, actorId, clock.instant(), false);
            recipients.addAll(c.activeMemberIds());
            return joined;
        });
        if (event != null) {
            broadcast(recipients, event);
        }
    }

    public void removeMember(String actorId, String conversationId, String userId) {
        Conversation c = group(conversationId);
        List<String> recipients = new ArrayList<>();
        MemberLeft event = withLock(c, () -> {
            if (actorId.equals(userId)) {
                requireActive(c, actorId);
            } else {
                requireAdmin(c, actorId);
            }
            Membership target = c.activeMember(userId);
            if (target == null) {
                throw new ChatException(userId + " is not a member of " + c.id);
            }
            recipients.addAll(c.activeMemberIds()); // includes the member leaving, so their devices learn it
            MemberLeft left = new MemberLeft(c.id, c.nextSeq(), clock.instant(), userId, actorId);
            c.append(left);
            target.leftSeq = left.seq();
            if (target.role == Role.ADMIN && c.activeMembers().stream().noneMatch(m -> m.role == Role.ADMIN)) {
                c.activeMembers().stream().min(Comparator.comparingLong(m -> m.joinedSeq))
                        .ifPresent(oldest -> oldest.role = Role.ADMIN); // a group is never left without an admin
            }
            return left;
        });
        broadcast(recipients, event);
    }

    public void leave(String userId, String conversationId) {
        removeMember(userId, conversationId, userId);
    }

    /** Active members in join order with their roles. */
    public Map<String, Role> members(String askerId, String conversationId) {
        Conversation c = conversation(conversationId);
        return withLock(c, () -> {
            requireMembership(c, askerId);
            Map<String, Role> result = new LinkedHashMap<>();
            c.activeMembers().forEach(m -> result.put(m.userId, m.role));
            return result;
        });
    }

    // ------------------------------------------------------------------ messages

    /**
     * Sends a message. {@code clientMessageId} is generated by the sending device; a retry with the same id
     * returns the original message instead of posting it twice.
     */
    public Message send(String senderId, String conversationId, String clientMessageId, String text) {
        Objects.requireNonNull(clientMessageId, "clientMessageId");
        String body = validateText(text);
        Conversation c = conversation(conversationId);
        List<String> recipients = new ArrayList<>();
        Message[] duplicate = new Message[1];
        MessagePosted event = withLock(c, () -> {
            requireActive(c, senderId);
            String dedupeKey = senderId + '\u0000' + clientMessageId;
            Long existing = c.seqForClientMessageId(dedupeKey);
            if (existing != null) {
                duplicate[0] = c.message(existing);
                return null;
            }
            checkNotBlocked(c, senderId);
            Instant now = clock.instant();
            long seq = c.nextSeq();
            Message message = new Message(ids.nextId(), c.id, seq, senderId, clientMessageId, body, now, null, false);
            MessagePosted posted = new MessagePosted(c.id, seq, now, message);
            c.append(posted);
            c.rememberClientMessageId(dedupeKey, seq);
            recipients.addAll(c.activeMemberIds());
            return posted;
        });
        if (event == null) {
            return duplicate[0];
        }
        Instant now = clock.instant();
        for (String recipient : recipients) {
            boolean reachedADevice = pushToUser(recipient, event);
            if (!reachedADevice && !recipient.equals(senderId) && !isMuted(recipient, c.id, now)) {
                notifyOffline(recipient, event.message());
            }
        }
        return event.message();
    }

    public Message edit(String userId, String conversationId, long seq, String newText) {
        String body = validateText(newText);
        Conversation c = conversation(conversationId);
        List<String> recipients = new ArrayList<>();
        Message[] result = new Message[1];
        MessageEdited event = withLock(c, () -> {
            requireActive(c, userId);
            Message current = requireMessage(c, seq);
            if (!current.senderId().equals(userId)) {
                throw new ChatException("Only the sender can edit a message");
            }
            if (current.deleted()) {
                throw new ChatException("Message " + seq + " was deleted");
            }
            Instant now = clock.instant();
            if (Duration.between(current.sentAt(), now).compareTo(settings.editWindow()) > 0) {
                throw new ChatException("Edit window of " + settings.editWindow().toMinutes() + " minutes has passed");
            }
            if (current.text().equals(body)) {
                result[0] = current;
                return null;
            }
            result[0] = current.withText(body, now);
            c.replaceMessage(result[0]);
            MessageEdited edited = new MessageEdited(c.id, c.nextSeq(), now, seq, body, userId);
            c.append(edited);
            recipients.addAll(c.activeMemberIds());
            return edited;
        });
        if (event != null) {
            broadcast(recipients, event);
        }
        return result[0];
    }

    /** Delete for everyone: the text is scrubbed from the log and a tombstone keeps the message's place. */
    public boolean delete(String userId, String conversationId, long seq) {
        Conversation c = conversation(conversationId);
        List<String> recipients = new ArrayList<>();
        MessageDeleted event = withLock(c, () -> {
            Membership actor = requireActive(c, userId);
            Message current = requireMessage(c, seq);
            if (current.deleted()) {
                return null;
            }
            boolean sender = current.senderId().equals(userId);
            boolean admin = c.type == ConversationType.GROUP && actor.role == Role.ADMIN;
            if (!sender && !admin) {
                throw new ChatException("Only the sender or a group admin can delete this message");
            }
            Instant now = clock.instant();
            if (!admin && Duration.between(current.sentAt(), now).compareTo(settings.deleteWindow()) > 0) {
                throw new ChatException("Delete window of " + settings.deleteWindow().toHours() + " hours has passed");
            }
            c.replaceMessage(current.asDeleted());
            MessageDeleted deleted = new MessageDeleted(c.id, c.nextSeq(), now, seq, userId);
            c.append(deleted);
            recipients.addAll(c.activeMemberIds());
            return deleted;
        });
        if (event == null) {
            return false;
        }
        broadcast(recipients, event);
        return true;
    }

    // ------------------------------------------------------------------ receipts and indicators

    /** Moves the read watermark forward (never back). Reading implies delivery. */
    public void markRead(String userId, String conversationId, long upToSeq) {
        Conversation c = conversation(conversationId);
        List<String> recipients = new ArrayList<>();
        ReadReceipt receipt = withLock(c, () -> {
            Membership member = requireMembership(c, userId);
            long target = Math.min(upToSeq, member.visibleUntil(c.lastSeq()));
            if (target <= c.readUpTo(member)) {
                return null;
            }
            c.setReadUpTo(userId, target);
            c.setDeliveredUpTo(userId, Math.max(c.deliveredUpTo(member), target));
            // direct chats tell the other person; groups only sync the reader's own devices (no N x N fan-out)
            recipients.addAll(c.type == ConversationType.DIRECT ? c.activeMemberIds() : List.of(userId));
            return new ReadReceipt(c.id, userId, target);
        });
        if (receipt != null) {
            broadcast(recipients, receipt);
        }
    }

    /** A device confirms it has stored everything up to {@code upToSeq}; this advances its sync cursor. */
    public void ack(String userId, String deviceId, String conversationId, long upToSeq) {
        Device device = device(userId, deviceId);
        Conversation c = conversation(conversationId);
        List<String> recipients = new ArrayList<>();
        DeliveryReceipt receipt = withLock(c, () -> {
            Membership member = requireMembership(c, userId);
            long target = Math.min(upToSeq, member.visibleUntil(c.lastSeq()));
            device.cursors.merge(c.id, target, Math::max);
            if (target <= c.deliveredUpTo(member)) {
                return null;
            }
            c.setDeliveredUpTo(userId, target);
            if (c.type != ConversationType.DIRECT) {
                return null; // group delivery status is computed on demand by receipts()
            }
            recipients.add(c.otherMember(userId));
            return new DeliveryReceipt(c.id, userId, target);
        });
        if (receipt != null) {
            broadcast(recipients, receipt);
        }
    }

    /** Status of one message for every other current member who could see it. */
    public Map<String, ReceiptStatus> receipts(String userId, String conversationId, long seq) {
        Conversation c = conversation(conversationId);
        return withLock(c, () -> {
            Membership asker = requireMembership(c, userId);
            Message message = requireMessage(c, seq);
            if (!asker.canSee(seq, c.lastSeq())) {
                throw new ChatException("Message " + seq + " is not visible to " + userId);
            }
            Map<String, ReceiptStatus> result = new LinkedHashMap<>();
            for (Membership member : c.activeMembers()) {
                if (member.userId.equals(message.senderId()) || member.joinedSeq > seq) {
                    continue;
                }
                ReceiptStatus status = c.readUpTo(member) >= seq ? ReceiptStatus.READ
                        : c.deliveredUpTo(member) >= seq ? ReceiptStatus.DELIVERED : ReceiptStatus.SENT;
                result.put(member.userId, status);
            }
            return result;
        });
    }

    public int unreadCount(String userId, String conversationId) {
        Conversation c = conversation(conversationId);
        return withLock(c, () -> countUnread(c, requireMembership(c, userId)));
    }

    /** Ephemeral "is typing" signal, throttled per user and conversation; returns false when throttled. */
    public boolean typing(String userId, String conversationId) {
        Conversation c = conversation(conversationId);
        List<String> recipients = withLock(c, () -> {
            requireActive(c, userId);
            List<String> others = new ArrayList<>(c.activeMemberIds());
            others.remove(userId);
            if (c.type == ConversationType.DIRECT && isBlockedEitherWay(userId, others.getFirst())) {
                others.clear();
            }
            return others;
        });
        Instant now = clock.instant();
        boolean[] accepted = new boolean[1];
        lastTyping.compute(key(userId, c.id), (k, last) -> {
            if (last != null && Duration.between(last, now).compareTo(settings.typingThrottle()) < 0) {
                return last;
            }
            accepted[0] = true;
            return now;
        });
        if (accepted[0]) {
            broadcast(recipients, new TypingIndicator(c.id, userId, now));
        }
        return accepted[0];
    }

    public void mute(String userId, String conversationId, Instant until) {
        Conversation c = conversation(conversationId);
        withLock(c, () -> requireMembership(c, userId));
        mutedUntil.put(key(userId, c.id), Objects.requireNonNull(until, "until"));
    }

    public void unmute(String userId, String conversationId) {
        mutedUntil.remove(key(userId, conversationId));
    }

    public void block(String blockerId, String blockedId) {
        user(blockerId);
        user(blockedId);
        if (blockerId.equals(blockedId)) {
            throw new ChatException("Users cannot block themselves");
        }
        blocked.computeIfAbsent(blockerId, k -> ConcurrentHashMap.newKeySet()).add(blockedId);
    }

    public void unblock(String blockerId, String blockedId) {
        blocked.getOrDefault(blockerId, Set.of()).remove(blockedId);
    }

    // ------------------------------------------------------------------ reading: history, sync, inbox

    /** Messages before {@code beforeSeq} (or the latest when null), newest page first, each page ascending. */
    public MessagePage history(String userId, String conversationId, Long beforeSeq, int limit) {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be between 1 and 100");
        }
        Conversation c = conversation(conversationId);
        return withLock(c, () -> {
            Membership member = requireMembership(c, userId);
            long seq = member.visibleUntil(c.lastSeq());
            if (beforeSeq != null) {
                seq = Math.min(seq, beforeSeq - 1);
            }
            Deque<Message> page = new ArrayDeque<>();
            for (; seq >= member.visibleFromSeq && page.size() < limit; seq--) {
                Message message = c.message(seq);
                if (message != null) {
                    page.addFirst(message);
                }
            }
            boolean hasMore = false;
            for (; seq >= member.visibleFromSeq && !hasMore; seq--) {
                hasMore = c.message(seq) != null;
            }
            List<Message> items = List.copyOf(page);
            return new MessagePage(items, items.isEmpty() ? null : items.getFirst().seq(), hasMore);
        });
    }

    /** Log entries after {@code afterSeq} that the user may see: how a device fills a gap it detected. */
    public List<ConversationEvent> eventsAfter(String userId, String conversationId, long afterSeq, int limit) {
        Conversation c = conversation(conversationId);
        return withLock(c, () -> {
            Membership member = requireMembership(c, userId);
            long from = Math.max(afterSeq, member.visibleFromSeq - 1);
            long to = Math.min(member.visibleUntil(c.lastSeq()), from + limit);
            return from >= to ? List.<ConversationEvent>of() : c.events(from, to);
        });
    }

    /** Everything this device has not acknowledged, up to {@code limitPerConversation} events per conversation. */
    public SyncResult sync(String userId, String deviceId, int limitPerConversation) {
        Device device = device(userId, deviceId);
        Map<String, List<ConversationEvent>> batches = new TreeMap<>();
        boolean hasMore = false;
        for (Conversation c : conversationsOf(userId)) {
            long[] remaining = new long[1];
            List<ConversationEvent> batch = withLock(c, () -> {
                Membership member = c.membership(userId);
                long from = Math.max(device.cursors.getOrDefault(c.id, 0L), member.syncFromSeq - 1);
                long end = member.visibleUntil(c.lastSeq());
                long to = Math.min(end, from + limitPerConversation);
                remaining[0] = end - to;
                return from >= to ? List.<ConversationEvent>of() : c.events(from, to);
            });
            if (!batch.isEmpty()) {
                batches.put(c.id, batch);
            }
            hasMore |= remaining[0] > 0;
        }
        return new SyncResult(batches, hasMore);
    }

    /** The seq a device has acknowledged in a conversation: where it starts applying pushed events. */
    public long syncPosition(String userId, String deviceId, String conversationId) {
        Device device = device(userId, deviceId);
        Conversation c = conversation(conversationId);
        return withLock(c, () -> Math.max(device.cursors.getOrDefault(c.id, 0L),
                requireMembership(c, userId).syncFromSeq - 1));
    }

    /** The inbox: active conversations, most recent activity first, with unread counts. */
    public List<ConversationSummary> conversations(String userId) {
        user(userId);
        List<ConversationSummary> inbox = new ArrayList<>();
        for (Conversation c : conversationsOf(userId)) {
            ConversationSummary summary = withLock(c, () -> {
                Membership member = c.activeMember(userId);
                if (member == null) {
                    return null;
                }
                Message last = null;
                for (long seq = c.lastSeq(); seq >= member.visibleFromSeq && last == null; seq--) {
                    last = c.message(seq);
                }
                String title = c.type == ConversationType.GROUP ? c.name : user(c.otherMember(userId)).name();
                return new ConversationSummary(c.id, c.type, title, last, countUnread(c, member), c.lastActivityAt());
            });
            if (summary != null) {
                inbox.add(summary);
            }
        }
        inbox.sort(Comparator.comparing(ConversationSummary::lastActivityAt).reversed()
                .thenComparing(ConversationSummary::conversationId));
        return inbox;
    }

    // ------------------------------------------------------------------ internals

    private MemberJoined join(Conversation c, String userId, Role role, String addedBy, Instant now, boolean founder) {
        long seq = c.nextSeq();
        long visibleFrom = founder || c.historyVisibleToNewMembers ? 1 : seq;
        c.putMember(new Membership(userId, role, seq, visibleFrom, founder ? 1 : seq));
        MemberJoined joined = new MemberJoined(c.id, seq, now, userId, addedBy);
        c.append(joined);
        conversationsByUser.get(userId).add(c.id);
        return joined;
    }

    private int countUnread(Conversation c, Membership member) {
        int unread = 0;
        long end = member.visibleUntil(c.lastSeq());
        for (long seq = c.readUpTo(member) + 1; seq <= end; seq++) {
            Message message = c.message(seq);
            if (message != null && !message.deleted() && !message.senderId().equals(member.userId)) {
                unread++;
            }
        }
        return unread;
    }

    private void checkNotBlocked(Conversation c, String senderId) {
        if (c.type != ConversationType.DIRECT) {
            return;
        }
        String other = c.otherMember(senderId);
        if (isBlocked(senderId, other)) {
            throw new ChatException("Unblock " + other + " to send messages");
        }
        if (isBlocked(other, senderId)) {
            throw new ChatException("Message could not be delivered"); // do not reveal that you were blocked
        }
    }

    private boolean isBlocked(String blockerId, String blockedId) {
        return blocked.getOrDefault(blockerId, Set.of()).contains(blockedId);
    }

    private boolean isBlockedEitherWay(String a, String b) {
        return isBlocked(a, b) || isBlocked(b, a);
    }

    private boolean isMuted(String userId, String conversationId, Instant now) {
        Instant until = mutedUntil.get(key(userId, conversationId));
        return until != null && until.isAfter(now);
    }

    private void broadcast(Collection<String> userIds, ServerEvent event) {
        for (String userId : userIds) {
            pushToUser(userId, event);
        }
    }

    /** Pushes to every connected device of the user; returns whether any device received it. */
    private boolean pushToUser(String userId, ServerEvent event) {
        boolean reached = false;
        for (String deviceId : devicesByUser.getOrDefault(userId, Set.of())) {
            Device device = devices.get(deviceId);
            EventSink sink = device == null ? null : device.sink.get();
            if (sink == null) {
                continue;
            }
            try {
                sink.push(event);
                reached = true;
            } catch (RuntimeException e) {
                // a dead socket: drop it; the device catches up from its cursor when it reconnects
                LOG.log(System.Logger.Level.DEBUG, "Dropping connection of device " + deviceId + ": " + e);
                disconnect(userId, deviceId, sink);
            }
        }
        return reached;
    }

    private void notifyOffline(String userId, Message message) {
        try {
            notifier.notifyOffline(userId, message);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Offline notification failed for " + userId + ": " + e);
        }
    }

    private void recordLastSeenIfOffline(String userId) {
        if (!isOnline(userId)) {
            lastSeen.put(userId, clock.instant());
        }
    }

    private List<Conversation> conversationsOf(String userId) {
        return conversationsByUser.getOrDefault(userId, Set.of()).stream()
                .map(conversations::get).filter(Objects::nonNull).toList();
    }

    private Conversation conversation(String conversationId) {
        Conversation c = conversations.get(conversationId);
        if (c == null) {
            throw new ChatException("Unknown conversation " + conversationId);
        }
        return c;
    }

    private Conversation group(String conversationId) {
        Conversation c = conversation(conversationId);
        if (c.type != ConversationType.GROUP) {
            throw new ChatException("Not a group conversation: " + conversationId);
        }
        return c;
    }

    private Device device(String userId, String deviceId) {
        Device device = devices.get(deviceId);
        if (device == null || !device.userId.equals(userId)) {
            throw new ChatException("Unknown device " + deviceId + " for user " + userId);
        }
        return device;
    }

    private String nextConversationId() {
        return "c" + conversationSequence.incrementAndGet();
    }

    private static Membership requireMembership(Conversation c, String userId) {
        Membership member = c.membership(userId);
        if (member == null) {
            throw new ChatException(userId + " is not a member of " + c.id);
        }
        return member;
    }

    private static Membership requireActive(Conversation c, String userId) {
        Membership member = c.activeMember(userId);
        if (member == null) {
            throw new ChatException(userId + " is not a member of " + c.id);
        }
        return member;
    }

    private static void requireAdmin(Conversation c, String userId) {
        if (requireActive(c, userId).role != Role.ADMIN) {
            throw new ChatException("Only admins can manage members");
        }
    }

    private static Message requireMessage(Conversation c, long seq) {
        Message message = c.message(seq);
        if (message == null) {
            throw new ChatException("No message with seq " + seq + " in " + c.id);
        }
        return message;
    }

    private String validateText(String text) {
        if (text == null || text.isBlank()) {
            throw new ChatException("Message text must not be blank");
        }
        // count code points, not UTF-16 chars, so an emoji counts once
        if (text.codePointCount(0, text.length()) > settings.maxMessageLength()) {
            throw new ChatException("Message is longer than " + settings.maxMessageLength() + " characters");
        }
        return text;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ChatException(field + " must not be blank");
        }
        return value;
    }

    private static String key(String userId, String conversationId) {
        return userId + '|' + conversationId;
    }

    private static <T> T withLock(Conversation c, Supplier<T> action) {
        c.lock.lock();
        try {
            return action.get();
        } finally {
            c.lock.unlock();
        }
    }
}
