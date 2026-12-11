// Guest x86_64 preload shim for BDS under box64.
// Android blocks NETLINK_ROUTE for apps, so interface enumeration fails and
// WebRTC/NetherNet ICE gathering never completes (HTTP 504 on POST /v1/join).
// Evidence: getifaddrs() shim loaded but was never called during join, so
// BDS/libwebrtc enumerates via raw AF_NETLINK/NETLINK_ROUTE sockets
// (RTM_GETLINK / RTM_GETADDR dumps). This shim therefore:
//   1. returns synthetic lo + wlan0 from getifaddrs(), and
//   2. intercepts AF_NETLINK/NETLINK_ROUTE sockets: the guest fd is one end
//      of an AF_UNIX datagram socketpair; dump requests sent on it are
//      answered synthetically (lo 127.0.0.1/8, wlan0 <BDS_SHIM_IP>/24)
//      written to the peer end, so poll/recv behave normally.
// All other sockets pass through via RTLD_NEXT, with raw-syscall fallback
// if RTLD_NEXT yields NULL or this shim itself (v3: exit 139 on device).
// Only socket/bind/connect/sendmsg/send/sendto/recvmsg/getsockname/
// setsockopt/close are intercepted; read/write/recv/dup/etc. are not.
// Env: BDS_SHIM_IP (default 192.168.10.31), BDS_SHIM_IFACE (default wlan0),
//      BDS_SHIM_NETMASK (default 255.255.255.0)
#define _GNU_SOURCE
#include <ifaddrs.h>
#include <net/if.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/uio.h>
#include <sys/syscall.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <unistd.h>

#ifndef SOL_NETLINK
#define SOL_NETLINK 270
#endif
#ifndef IFA_FLAGS
#define IFA_FLAGS 8
#endif
#ifndef IFLA_OPERSTATE
#define IFLA_OPERSTATE 16
#endif
#ifndef IFLA_LINKMODE
#define IFLA_LINKMODE 17
#endif
#ifndef IF_OPER_UP
#define IF_OPER_UP 6
#endif

static void logmsg(const char *m) {
    // raw syscall: never recurse into intercepted symbols
    syscall(SYS_write, 2, "[BDS-SHIM] ", 11);
    syscall(SYS_write, 2, m, strlen(m));
    syscall(SYS_write, 2, "\n", 1);
}

static void logfmt(const char *fmt, ...) {
    char buf[256];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    logmsg(buf);
}

__attribute__((constructor)) static void shim_init(void) {
    logmsg("guest getifaddrs+netlink shim v3 loaded");
}

static const char *shim_ip(void) {
    const char *v = getenv("BDS_SHIM_IP");
    return (v && *v) ? v : "192.168.10.31";
}
static const char *shim_iface(void) {
    const char *v = getenv("BDS_SHIM_IFACE");
    return (v && *v) ? v : "wlan0";
}
static const char *shim_mask(void) {
    const char *v = getenv("BDS_SHIM_NETMASK");
    return (v && *v) ? v : "255.255.255.0";
}
static int prefixlen_of(const char *mask) {
    struct in_addr a;
    if (inet_pton(AF_INET, mask, &a) != 1) return 24;
    unsigned int m = ntohl(a.s_addr);
    int n = 0;
    while (m) { n += m & 1; m >>= 1; }
    return n;
}

/* ---------------- getifaddrs (kept from v1) ---------------- */

struct entry {
    struct ifaddrs ifa;
    struct sockaddr_in addr;
    struct sockaddr_in netmask;
    struct sockaddr_in broad;
    char name[16];
};

static void fill(struct entry *e, const char *name, const char *ip,
                 const char *mask, unsigned flags) {
    memset(e, 0, sizeof(*e));
    strncpy(e->name, name, sizeof(e->name) - 1);
    e->ifa.ifa_name = e->name;
    e->ifa.ifa_flags = flags;
    e->addr.sin_family = AF_INET;
    inet_pton(AF_INET, ip, &e->addr.sin_addr);
    e->ifa.ifa_addr = (struct sockaddr *)&e->addr;
    e->netmask.sin_family = AF_INET;
    inet_pton(AF_INET, mask, &e->netmask.sin_addr);
    e->ifa.ifa_netmask = (struct sockaddr *)&e->netmask;
    e->broad.sin_family = AF_INET;
    e->broad.sin_addr.s_addr =
        (e->addr.sin_addr.s_addr & e->netmask.sin_addr.s_addr) |
        ~e->netmask.sin_addr.s_addr;
    e->ifa.ifa_broadaddr = (struct sockaddr *)&e->broad;
}

int getifaddrs(struct ifaddrs **ifap) {
    struct entry *list = calloc(2, sizeof(struct entry));
    if (!list) return -1;
    fill(&list[0], "lo", "127.0.0.1", "255.0.0.0",
         IFF_UP | IFF_RUNNING | IFF_LOOPBACK);
    fill(&list[1], shim_iface(), shim_ip(), shim_mask(),
         IFF_UP | IFF_RUNNING | IFF_BROADCAST | IFF_MULTICAST);
    list[0].ifa.ifa_next = &list[1].ifa;
    list[1].ifa.ifa_next = NULL;
    *ifap = &list[0].ifa;
    logfmt("getifaddrs -> lo 127.0.0.1, %s %s/%s",
           shim_iface(), shim_ip(), shim_mask());
    return 0;
}

void freeifaddrs(struct ifaddrs *ifa) {
    free(ifa);
}

unsigned int if_nametoindex(const char *ifname) {
    if (!ifname) return 0;
    if (strcmp(ifname, "lo") == 0) return 1;
    if (strcmp(ifname, shim_iface()) == 0) return 2;
    return 0;
}

char *if_indextoname(unsigned int ifindex, char *ifname) {
    if (!ifname) return NULL;
    if (ifindex == 1) { strcpy(ifname, "lo"); return ifname; }
    if (ifindex == 2) { strcpy(ifname, shim_iface()); return ifname; }
    return NULL;
}

/* ---------------- real function resolution ---------------- */

int socket(int, int, int);
int bind(int, const struct sockaddr *, socklen_t);
int connect(int, const struct sockaddr *, socklen_t);
ssize_t sendmsg(int, const struct msghdr *, int);
ssize_t send(int, const void *, size_t, int);
ssize_t sendto(int, const void *, size_t, int,
               const struct sockaddr *, socklen_t);
ssize_t recvmsg(int, struct msghdr *, int);
int close(int);
int getsockname(int, struct sockaddr *, socklen_t *);
int setsockopt(int, int, int, const void *, socklen_t);


typedef int (*socket_fn)(int, int, int);
typedef int (*bind_fn)(int, const struct sockaddr *, socklen_t);
typedef int (*connect_fn)(int, const struct sockaddr *, socklen_t);
typedef ssize_t (*sendmsg_fn)(int, const struct msghdr *, int);
typedef ssize_t (*send_fn)(int, const void *, size_t, int);
typedef ssize_t (*sendto_fn)(int, const void *, size_t, int,
                             const struct sockaddr *, socklen_t);
typedef ssize_t (*recvmsg_fn)(int, struct msghdr *, int);
typedef int (*close_fn)(int);
typedef int (*getsockname_fn)(int, struct sockaddr *, socklen_t *);
typedef int (*setsockopt_fn)(int, int, int, const void *, socklen_t);

static socket_fn real_socket;
static bind_fn real_bind;
static connect_fn real_connect;
static sendmsg_fn real_sendmsg;
static send_fn real_send;
static sendto_fn real_sendto;
static recvmsg_fn real_recvmsg;
static close_fn real_close;
static getsockname_fn real_getsockname;
static setsockopt_fn real_setsockopt;

static volatile int resolve_lock;
static volatile int resolved;
static __thread int in_resolve;

/* v3 crash fix: under BOX64_FORCE_LD_PRELOAD, dlsym(RTLD_NEXT) may return
 * NULL or this shim's own function; calling either segfaults (exit 139 on
 * device, before any netlink log). Treat both as unresolved and fall back
 * to raw syscalls, which box64 translates. BDS_SHIM_FORCE_SYSCALL=1 forces
 * the fallback path for local testing. */
static void *resolve_one(const char *name, void *own) {
    const char *force = getenv("BDS_SHIM_FORCE_SYSCALL");
    if (force && force[0] == '1') return NULL;
    void *fn = dlsym(RTLD_NEXT, name);
    if (fn == own) return NULL;
    return fn;
}

static void resolve_reals(void) {
    if (resolved || in_resolve) return;
    while (__sync_lock_test_and_set(&resolve_lock, 1)) { }
    if (!resolved) {
        in_resolve = 1;
        real_socket = (socket_fn)resolve_one("socket", (void *)socket);
        real_bind = (bind_fn)resolve_one("bind", (void *)bind);
        real_connect = (connect_fn)resolve_one("connect", (void *)connect);
        real_sendmsg = (sendmsg_fn)resolve_one("sendmsg", (void *)sendmsg);
        real_send = (send_fn)resolve_one("send", (void *)send);
        real_sendto = (sendto_fn)resolve_one("sendto", (void *)sendto);
        real_recvmsg = (recvmsg_fn)resolve_one("recvmsg", (void *)recvmsg);
        real_close = (close_fn)resolve_one("close", (void *)close);
        real_getsockname = (getsockname_fn)resolve_one(
            "getsockname", (void *)getsockname);
        real_setsockopt = (setsockopt_fn)resolve_one(
            "setsockopt", (void *)setsockopt);
        in_resolve = 0;
        resolved = 1;
        logfmt("reals socket=%p bind=%p connect=%p sendmsg=%p recvmsg=%p "
               "close=%p (NULL = syscall fallback)",
               (void *)real_socket, (void *)real_bind,
               (void *)real_connect, (void *)real_sendmsg,
               (void *)real_recvmsg, (void *)real_close);
    }
    __sync_lock_release(&resolve_lock);
}

/* passthrough helpers: real fn if resolved, else raw syscall */
static int call_socket(int d, int t, int pr) {
    if (real_socket) return real_socket(d, t, pr);
    return (int)syscall(SYS_socket, d, t, pr);
}
static int call_bind(int fd, const struct sockaddr *a, socklen_t l) {
    if (real_bind) return real_bind(fd, a, l);
    return (int)syscall(SYS_bind, fd, a, l);
}
static int call_connect(int fd, const struct sockaddr *a, socklen_t l) {
    if (real_connect) return real_connect(fd, a, l);
    return (int)syscall(SYS_connect, fd, a, l);
}
static ssize_t call_sendmsg(int fd, const struct msghdr *m, int f) {
    if (real_sendmsg) return real_sendmsg(fd, m, f);
    return syscall(SYS_sendmsg, fd, m, f);
}
static ssize_t call_send(int fd, const void *b, size_t l, int f) {
    if (real_send) return real_send(fd, b, l, f);
    return syscall(SYS_sendto, fd, b, l, f, NULL, 0);
}
static ssize_t call_sendto(int fd, const void *b, size_t l, int f,
                           const struct sockaddr *a, socklen_t al) {
    if (real_sendto) return real_sendto(fd, b, l, f, a, al);
    return syscall(SYS_sendto, fd, b, l, f, a, al);
}
static ssize_t call_recvmsg(int fd, struct msghdr *m, int f) {
    if (real_recvmsg) return real_recvmsg(fd, m, f);
    return syscall(SYS_recvmsg, fd, m, f);
}
static int call_close(int fd) {
    if (real_close) return real_close(fd);
    return (int)syscall(SYS_close, fd);
}
static int call_getsockname(int fd, struct sockaddr *a, socklen_t *l) {
    if (real_getsockname) return real_getsockname(fd, a, l);
    return (int)syscall(SYS_getsockname, fd, a, l);
}
static int call_setsockopt(int fd, int lv, int op, const void *v,
                           socklen_t l) {
    if (real_setsockopt) return real_setsockopt(fd, lv, op, v, l);
    return (int)syscall(SYS_setsockopt, fd, lv, op, v, l);
}

/* ---------------- marked netlink fd table ---------------- */

#define MAX_NL_FDS 128
struct nl_fd {
    int fd;       /* guest-visible fd, -1 = free slot */
    int peer;     /* our end of the socketpair */
    unsigned pid; /* bound nl_pid */
    int refs;     /* dup refcount for peer */
};
static struct nl_fd nl_fds[MAX_NL_FDS];
static volatile int table_lock;
static int table_init_done;

static void table_lock_acquire(void) {
    while (__sync_lock_test_and_set(&table_lock, 1)) { }
    if (!table_init_done) {
        for (int i = 0; i < MAX_NL_FDS; i++) nl_fds[i].fd = -1;
        table_init_done = 1;
    }
}
static void table_lock_release(void) { __sync_lock_release(&table_lock); }

/* caller holds table lock; returns slot index or -1 */
static int find_slot_locked(int fd) {
    for (int i = 0; i < MAX_NL_FDS; i++)
        if (nl_fds[i].fd == fd) return i;
    return -1;
}

static int lookup_peer(int fd, unsigned *pid_out) {
    table_lock_acquire();
    int i = find_slot_locked(fd);
    int peer = (i >= 0) ? nl_fds[i].peer : -1;
    if (i >= 0 && pid_out) *pid_out = nl_fds[i].pid;
    table_lock_release();
    return peer;
}

/* ---------------- synthetic netlink answers ---------------- */

struct buf {
    unsigned char data[16384];
    size_t len;
};

static void add_attr(struct buf *b, unsigned short type,
                     const void *data, size_t datalen) {
    size_t attr_len = RTA_LENGTH(datalen);
    if (b->len + RTA_ALIGN(attr_len) > sizeof(b->data)) return;
    struct rtattr *rta = (struct rtattr *)(b->data + b->len);
    rta->rta_type = type;
    rta->rta_len = attr_len;
    if (datalen) memcpy(RTA_DATA(rta), data, datalen);
    size_t padded = RTA_ALIGN(attr_len);
    if (padded > attr_len)
        memset(b->data + b->len + attr_len, 0, padded - attr_len);
    b->len += padded;
}

static struct nlmsghdr *start_msg(struct buf *b, unsigned short type,
                                  unsigned short flags, unsigned seq,
                                  unsigned pid, size_t payload_len) {
    size_t msg_len = NLMSG_LENGTH(payload_len);
    if (b->len + NLMSG_ALIGN(msg_len) > sizeof(b->data)) return NULL;
    struct nlmsghdr *h = (struct nlmsghdr *)(b->data + b->len);
    memset(h, 0, NLMSG_ALIGN(msg_len));
    h->nlmsg_len = msg_len;
    h->nlmsg_type = type;
    h->nlmsg_flags = flags;
    h->nlmsg_seq = seq;
    h->nlmsg_pid = pid;
    b->len += NLMSG_ALIGN(msg_len);
    return h;
}

static void finish_msg(struct buf *b, struct nlmsghdr *h) {
    if (!h) return;
    h->nlmsg_len = (unsigned char *)b->data + b->len - (unsigned char *)h;
}

struct iface_info {
    const char *name;
    int index;
    unsigned flags;
    unsigned short type; /* ARPHRD_* */
    const char *ip;
    int prefixlen;
    unsigned char mac[6];
    unsigned char scope;
};

static void build_link_msg(struct buf *b, const struct iface_info *fi,
                           unsigned seq, unsigned pid) {
    struct nlmsghdr *h = start_msg(b, RTM_NEWLINK, NLM_F_MULTI, seq, pid,
                                   sizeof(struct ifinfomsg));
    if (!h) return;
    struct ifinfomsg *ifi = NLMSG_DATA(h);
    ifi->ifi_family = AF_UNSPEC;
    ifi->ifi_type = fi->type;
    ifi->ifi_index = fi->index;
    ifi->ifi_flags = fi->flags;
    ifi->ifi_change = 0;
    add_attr(b, IFLA_IFNAME, fi->name, strlen(fi->name) + 1);
    unsigned mtu = 1500;
    add_attr(b, IFLA_MTU, &mtu, sizeof(mtu));
    add_attr(b, IFLA_ADDRESS, fi->mac, 6);
    unsigned char bcast[6] = {0xff, 0xff, 0xff, 0xff, 0xff, 0xff};
    add_attr(b, IFLA_BROADCAST, bcast, 6);
    unsigned char oper = IF_OPER_UP;
    add_attr(b, IFLA_OPERSTATE, &oper, 1);
    unsigned char linkmode = 0;
    add_attr(b, IFLA_LINKMODE, &linkmode, 1);
    unsigned txqlen = 1000;
    add_attr(b, IFLA_TXQLEN, &txqlen, sizeof(txqlen));
    finish_msg(b, h);
}

static void build_addr_msg(struct buf *b, const struct iface_info *fi,
                           unsigned seq, unsigned pid) {
    struct nlmsghdr *h = start_msg(b, RTM_NEWADDR, NLM_F_MULTI, seq, pid,
                                   sizeof(struct ifaddrmsg));
    if (!h) return;
    struct ifaddrmsg *ifa = NLMSG_DATA(h);
    ifa->ifa_family = AF_INET;
    ifa->ifa_prefixlen = fi->prefixlen;
    ifa->ifa_flags = IFA_F_PERMANENT;
    ifa->ifa_scope = fi->scope;
    ifa->ifa_index = fi->index;
    struct in_addr ip, mask, broad;
    inet_pton(AF_INET, fi->ip, &ip);
    mask.s_addr = htonl(fi->prefixlen ? (~0u << (32 - fi->prefixlen)) : 0);
    broad.s_addr = (ip.s_addr & mask.s_addr) | ~mask.s_addr;
    add_attr(b, IFA_ADDRESS, &ip, 4);
    add_attr(b, IFA_LOCAL, &ip, 4);
    if (fi->flags & IFF_BROADCAST)
        add_attr(b, IFA_BROADCAST, &broad, 4);
    add_attr(b, IFA_LABEL, fi->name, strlen(fi->name) + 1);
    unsigned flags32 = IFA_F_PERMANENT;
    add_attr(b, IFA_FLAGS, &flags32, sizeof(flags32));
    finish_msg(b, h);
}

static void build_route_msg(struct buf *b, unsigned seq, unsigned pid) {
    struct nlmsghdr *h = start_msg(b, RTM_NEWROUTE, NLM_F_MULTI, seq, pid,
                                   sizeof(struct rtmsg));
    if (!h) return;
    struct rtmsg *r = NLMSG_DATA(h);
    r->rtm_family = AF_INET;
    r->rtm_dst_len = 0;
    r->rtm_src_len = 0;
    r->rtm_tos = 0;
    r->rtm_table = RT_TABLE_MAIN;
    r->rtm_protocol = RTPROT_BOOT;
    r->rtm_scope = RT_SCOPE_UNIVERSE;
    r->rtm_type = RTN_UNICAST;
    r->rtm_flags = 0;
    struct in_addr ip, mask, gw;
    inet_pton(AF_INET, shim_ip(), &ip);
    inet_pton(AF_INET, shim_mask(), &mask);
    gw.s_addr = (ip.s_addr & mask.s_addr) | htonl(1);
    add_attr(b, RTA_GATEWAY, &gw, 4);
    int oif = 2;
    add_attr(b, RTA_OIF, &oif, sizeof(oif));
    add_attr(b, RTA_PREFSRC, &ip, 4);
    finish_msg(b, h);
}

static void build_done(struct buf *b, unsigned seq, unsigned pid) {
    struct nlmsghdr *h = start_msg(b, NLMSG_DONE, NLM_F_MULTI, seq, pid,
                                   sizeof(int));
    if (!h) return;
    int err = 0;
    memcpy(NLMSG_DATA(h), &err, sizeof(err));
    finish_msg(b, h);
}

static void build_ack(struct buf *b, const struct nlmsghdr *req,
                      unsigned pid) {
    struct nlmsghdr *h = start_msg(b, NLMSG_ERROR, 0, req->nlmsg_seq, pid,
                                   sizeof(struct nlmsgerr));
    if (!h) return;
    struct nlmsgerr *e = NLMSG_DATA(h);
    e->error = 0;
    memcpy(&e->msg, req, sizeof(struct nlmsghdr));
    finish_msg(b, h);
}

/* Answer one request datagram; returns response in b (possibly empty). */
static void answer_request(const unsigned char *data, size_t len,
                           unsigned bound_pid, struct buf *b) {
    b->len = 0;
    struct iface_info ifaces[2];
    memset(ifaces, 0, sizeof(ifaces));
    ifaces[0].name = "lo";
    ifaces[0].index = 1;
    ifaces[0].flags = IFF_UP | IFF_RUNNING | IFF_LOOPBACK;
    ifaces[0].type = 772; /* ARPHRD_LOOPBACK */
    ifaces[0].ip = "127.0.0.1";
    ifaces[0].prefixlen = 8;
    ifaces[0].scope = RT_SCOPE_HOST;
    ifaces[1].name = shim_iface();
    ifaces[1].index = 2;
    ifaces[1].flags = IFF_UP | IFF_RUNNING | IFF_BROADCAST | IFF_MULTICAST;
    ifaces[1].type = 1; /* ARPHRD_ETHER */
    ifaces[1].ip = shim_ip();
    ifaces[1].prefixlen = prefixlen_of(shim_mask());
    ifaces[1].scope = RT_SCOPE_UNIVERSE;
    unsigned char mac[6] = {0x02, 0x11, 0x22, 0x33, 0x44, 0x55};
    memcpy(ifaces[1].mac, mac, 6);

    size_t off = 0;
    while (off + sizeof(struct nlmsghdr) <= len) {
        const struct nlmsghdr *req =
            (const struct nlmsghdr *)(data + off);
        if (req->nlmsg_len < sizeof(struct nlmsghdr) ||
            off + req->nlmsg_len > len)
            break;
        unsigned pid = req->nlmsg_pid ? req->nlmsg_pid : bound_pid;
        int family = AF_UNSPEC;
        int want_index = 0;
        if ((req->nlmsg_type == RTM_GETLINK &&
             req->nlmsg_len >= NLMSG_LENGTH(sizeof(struct ifinfomsg))) ||
            (req->nlmsg_type == RTM_GETADDR &&
             req->nlmsg_len >= NLMSG_LENGTH(sizeof(struct ifaddrmsg)))) {
            /* ifinfomsg/ifaddrmsg share family at offset 0; index differs */
            const unsigned char *p = NLMSG_DATA(req);
            family = p[0];
            if (req->nlmsg_type == RTM_GETLINK) {
                const struct ifinfomsg *ifi = NLMSG_DATA(req);
                want_index = ifi->ifi_index;
            } else {
                const struct ifaddrmsg *ifa = NLMSG_DATA(req);
                want_index = (int)ifa->ifa_index;
            }
        }
        logfmt("netlink request type=%u flags=0x%x seq=%u pid=%u family=%d",
               req->nlmsg_type, req->nlmsg_flags, req->nlmsg_seq,
               req->nlmsg_pid, family);
        switch (req->nlmsg_type) {
        case RTM_GETLINK:
            for (int i = 0; i < 2; i++) {
                if (want_index && want_index != ifaces[i].index) continue;
                build_link_msg(b, &ifaces[i], req->nlmsg_seq, pid);
            }
            build_done(b, req->nlmsg_seq, pid);
            break;
        case RTM_GETADDR:
            if (family == AF_UNSPEC || family == AF_INET) {
                for (int i = 0; i < 2; i++) {
                    if (want_index && want_index != ifaces[i].index)
                        continue;
                    build_addr_msg(b, &ifaces[i], req->nlmsg_seq, pid);
                }
            }
            build_done(b, req->nlmsg_seq, pid);
            break;
        case RTM_GETROUTE:
            if (family == AF_UNSPEC || family == AF_INET)
                build_route_msg(b, req->nlmsg_seq, pid);
            build_done(b, req->nlmsg_seq, pid);
            break;
        default:
            if (req->nlmsg_flags & NLM_F_ACK)
                build_ack(b, req, pid);
            break;
        }
        off += NLMSG_ALIGN(req->nlmsg_len);
    }
}

/* Queue a synthetic answer for a marked fd. Returns bytes "sent". */
static ssize_t nl_send(int fd, const unsigned char *data, size_t len) {
    unsigned bound_pid = 0;
    int peer = lookup_peer(fd, &bound_pid);
    if (peer < 0) return -1;
    struct buf *b = malloc(sizeof(struct buf));
    if (!b) { errno = ENOMEM; return -1; }
    answer_request(data, len, bound_pid, b);
    if (b->len > 0) {
        resolve_reals();
        ssize_t w = syscall(SYS_write, peer, b->data, b->len);
        logfmt("netlink answer fd=%d bytes=%zd", fd, w);
        if (w < 0) { int e = errno; free(b); errno = e; return -1; }
    } else {
        logfmt("netlink request fd=%d no answer needed", fd);
    }
    free(b);
    return (ssize_t)len;
}

/* ---------------- intercepted socket API ---------------- */

int socket(int domain, int type, int protocol) {
    resolve_reals();
    if (domain == AF_NETLINK && protocol == NETLINK_ROUTE) {
        int sv[2];
        if (syscall(SYS_socketpair, AF_UNIX, SOCK_DGRAM, 0, sv) != 0) {
            logfmt("netlink socketpair failed errno=%d", errno);
            return -1;
        }
        if (type & SOCK_NONBLOCK) {
            int fl = fcntl(sv[0], F_GETFL, 0);
            if (fl >= 0) fcntl(sv[0], F_SETFL, fl | O_NONBLOCK);
        }
        if (type & SOCK_CLOEXEC) fcntl(sv[0], F_SETFD, FD_CLOEXEC);
        table_lock_acquire();
        int slot = -1;
        for (int i = 0; i < MAX_NL_FDS; i++)
            if (nl_fds[i].fd < 0) { slot = i; break; }
        if (slot >= 0) {
            nl_fds[slot].fd = sv[0];
            nl_fds[slot].peer = sv[1];
            nl_fds[slot].pid = 0;
            nl_fds[slot].refs = 1;
        }
        table_lock_release();
        if (slot < 0) {
            syscall(SYS_close, sv[0]);
            syscall(SYS_close, sv[1]);
            errno = EMFILE;
            return -1;
        }
        logfmt("netlink socket fd=%d (synthetic)", sv[0]);
        return sv[0];
    }
    return call_socket(domain, type, protocol);
}

int bind(int fd, const struct sockaddr *addr, socklen_t len) {
    resolve_reals();
    table_lock_acquire();
    int i = find_slot_locked(fd);
    if (i >= 0) {
        unsigned pid = 0;
        if (addr && len >= sizeof(struct sockaddr_nl) &&
            addr->sa_family == AF_NETLINK)
            pid = ((const struct sockaddr_nl *)addr)->nl_pid;
        nl_fds[i].pid = pid ? pid : (unsigned)getpid();
        unsigned stored = nl_fds[i].pid;
        table_lock_release();
        logfmt("netlink bind fd=%d pid=%u", fd, stored);
        return 0;
    }
    table_lock_release();
    return call_bind(fd, addr, len);
}

int connect(int fd, const struct sockaddr *addr, socklen_t len) {
    resolve_reals();
    if (lookup_peer(fd, NULL) >= 0) {
        logfmt("netlink connect fd=%d (pretend ok)", fd);
        return 0;
    }
    return call_connect(fd, addr, len);
}

ssize_t sendmsg(int fd, const struct msghdr *msg, int flags) {
    resolve_reals();
    if (lookup_peer(fd, NULL) >= 0) {
        size_t total = 0;
        for (int i = 0; i < msg->msg_iovlen; i++)
            total += msg->msg_iov[i].iov_len;
        unsigned char *data = malloc(total ? total : 1);
        if (!data) { errno = ENOMEM; return -1; }
        size_t off = 0;
        for (int i = 0; i < msg->msg_iovlen; i++) {
            memcpy(data + off, msg->msg_iov[i].iov_base,
                   msg->msg_iov[i].iov_len);
            off += msg->msg_iov[i].iov_len;
        }
        ssize_t r = nl_send(fd, data, total);
        free(data);
        return r;
    }
    return call_sendmsg(fd, msg, flags);
}

ssize_t send(int fd, const void *buf, size_t len, int flags) {
    resolve_reals();
    if (lookup_peer(fd, NULL) >= 0)
        return nl_send(fd, buf, len);
    return call_send(fd, buf, len, flags);
}

ssize_t sendto(int fd, const void *buf, size_t len, int flags,
               const struct sockaddr *addr, socklen_t alen) {
    resolve_reals();
    if (lookup_peer(fd, NULL) >= 0)
        return nl_send(fd, buf, len);
    return call_sendto(fd, buf, len, flags, addr, alen);
}



static void fill_kernel_addr(struct sockaddr *addr, socklen_t *len) {
    if (!addr || !len || *len < sizeof(struct sockaddr_nl)) return;
    struct sockaddr_nl *nl = (struct sockaddr_nl *)addr;
    memset(nl, 0, sizeof(*nl));
    nl->nl_family = AF_NETLINK;
    nl->nl_pid = 0; /* kernel */
    nl->nl_groups = 0;
    *len = sizeof(*nl);
}

ssize_t recvmsg(int fd, struct msghdr *msg, int flags) {
    resolve_reals();
    int is_nl = lookup_peer(fd, NULL) >= 0;
    ssize_t r = call_recvmsg(fd, msg, flags);
    if (is_nl) {
        logfmt("netlink recvmsg fd=%d bytes=%zd", fd, r);
        if (r >= 0 && msg->msg_name) {
            socklen_t l = msg->msg_namelen;
            fill_kernel_addr(msg->msg_name, &l);
            msg->msg_namelen = l;
        }
    }
    return r;
}




int getsockname(int fd, struct sockaddr *addr, socklen_t *len) {
    resolve_reals();
    unsigned pid = 0;
    if (lookup_peer(fd, &pid) >= 0) {
        if (addr && len && *len >= sizeof(struct sockaddr_nl)) {
            struct sockaddr_nl *nl = (struct sockaddr_nl *)addr;
            memset(nl, 0, sizeof(*nl));
            nl->nl_family = AF_NETLINK;
            nl->nl_pid = pid ? pid : (unsigned)getpid();
            *len = sizeof(*nl);
        }
        logfmt("netlink getsockname fd=%d pid=%u", fd, pid);
        return 0;
    }
    return call_getsockname(fd, addr, len);
}


int setsockopt(int fd, int level, int optname,
               const void *optval, socklen_t optlen) {
    resolve_reals();
    if (lookup_peer(fd, NULL) >= 0) {
        if (level == SOL_NETLINK) {
            logfmt("netlink setsockopt fd=%d opt=%d (pretend ok)",
                   fd, optname);
            return 0;
        }
        int r = call_setsockopt(fd, level, optname, optval, optlen);
        if (r != 0) {
            logfmt("netlink setsockopt fd=%d level=%d opt=%d failed, pretend ok",
                   fd, level, optname);
            return 0;
        }
        return r;
    }
    return call_setsockopt(fd, level, optname, optval, optlen);
}






int close(int fd) {
    resolve_reals();
    int peer_to_close = -1;
    table_lock_acquire();
    int i = find_slot_locked(fd);
    if (i >= 0) {
        if (--nl_fds[i].refs <= 0)
            peer_to_close = nl_fds[i].peer;
        nl_fds[i].fd = -1;
        logfmt("netlink close fd=%d", fd);
    }
    table_lock_release();
    int r = call_close(fd);
    if (peer_to_close >= 0) syscall(SYS_close, peer_to_close);
    return r;
}
