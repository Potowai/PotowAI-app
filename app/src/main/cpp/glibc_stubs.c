/*
 * Compatibility stubs for linking host-built libstdc++ objects against
 * Android bionic. The embedded engine is compiled with the host aarch64
 * gcc (fast, native) and linked with the NDK linker against bionic;
 * libstdc++ references a handful of glibc-only symbols. Each stub below
 * forwards to the bionic equivalent (or a safe no-op for locale/unwind
 *dlopen-adjacent helpers that this app never exercises paths through).
 * This file is only used by scripts/build-llama-android.sh's hybrid link;
 * a plain NDK build does not need it.
 */
#include <stddef.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <wchar.h>
#include <wctype.h>
#include <iconv.h>
#include <locale.h>
#include <unistd.h>
#include <sys/syscall.h>
#include <pthread.h>
#include <errno.h>

extern int *__errno(void);

/* Bionic public locale functions, called by their plain names via asm
 * aliases (host glibc headers would otherwise redirect these calls to
 * the __-prefixed glibc internal symbols we are stubbing). */
extern locale_t plain_newlocale(int, const char *, locale_t) __asm__("newlocale");
extern locale_t plain_duplocale(locale_t) __asm__("duplocale");
extern void plain_freelocale(locale_t) __asm__("freelocale");
extern locale_t plain_uselocale(locale_t) __asm__("uselocale");
extern int plain_strcoll_l(const char *, const char *, locale_t) __asm__("strcoll_l");
extern size_t plain_strftime_l(char *, size_t, const char *, const struct tm *, locale_t) __asm__("strftime_l");
extern size_t plain_strxfrm_l(char *, const char *, size_t, locale_t) __asm__("strxfrm_l");
extern double plain_strtod_l(const char *, char **, locale_t) __asm__("strtod_l");
extern float plain_strtof_l(const char *, char **, locale_t) __asm__("strtof_l");
extern int plain_wcscoll_l(const wchar_t *, const wchar_t *, locale_t) __asm__("wcscoll_l");
extern size_t plain_wcsxfrm_l(wchar_t *, const wchar_t *, size_t, locale_t) __asm__("wcsxfrm_l");
extern int plain_iswctype_l(wint_t, wctype_t, locale_t) __asm__("iswctype_l");
extern wctype_t plain_wctype_l(const char *, locale_t) __asm__("wctype_l");
extern wint_t plain_towlower_l(wint_t, locale_t) __asm__("towlower_l");
extern wint_t plain_towupper_l(wint_t, locale_t) __asm__("towupper_l");
extern char *plain_nl_langinfo_l(int, locale_t) __asm__("nl_langinfo_l");

int *__errno_location(void) { return __errno(); }

unsigned long __getauxval(unsigned long type) {
    (void) type; /* no SME/HWCAP features assumed: safe conservative answer */
    return 0;
}

/* Host glibc redirects strtol/vsscanf to __isoc23_* — call the plain
   bionic names explicitly to avoid self-recursion. */
extern long plain_strtol(const char *, char **, int) __asm__("strtol");
extern int plain_vsscanf(const char *, const char *, va_list) __asm__("vsscanf");

long __isoc23_strtol(const char *s, char **e, int b) { return plain_strtol(s, e, b); }

int __libc_single_threaded = 0;

char *__nl_langinfo_l(int item, locale_t locale) {
    return plain_nl_langinfo_l(item, locale);
}

int __strcoll_l(const char *a, const char *b, locale_t l) {
    return plain_strcoll_l(a, b, l);
}

size_t __strftime_l(char *buf, size_t max, const char *fmt, const struct tm *tm, locale_t l) {
    return plain_strftime_l(buf, max, fmt, tm, l);
}

size_t __strxfrm_l(char *dest, const char *src, size_t n, locale_t l) {
    return plain_strxfrm_l(dest, src, n, l);
}

locale_t __uselocale(locale_t nl) {
    return plain_uselocale(nl);
}

int __wcscoll_l(const wchar_t *a, const wchar_t *b, locale_t l) {
    return plain_wcscoll_l(a, b, l);
}

size_t __wcsftime_l(wchar_t *buf, size_t max, const wchar_t *fmt, const struct tm *tm, locale_t l) {
    (void) l;
    return wcsftime(buf, max, fmt, tm);
}

size_t __wcsxfrm_l(wchar_t *dest, const wchar_t *src, size_t n, locale_t l) {
    return plain_wcsxfrm_l(dest, src, n, l);
}

wchar_t *__wmemcpy_chk(wchar_t *d, const wchar_t *s, size_t n, size_t bos) {
    (void) bos;
    return wmemcpy(d, s, n);
}

wchar_t *__wmemset_chk(wchar_t *d, wchar_t c, size_t n, size_t bos) {
    (void) bos;
    return wmemset(d, c, n);
}

/*
 * Real _dl_find_object via dl_iterate_phdr (bionic has no _dl_find_object;
 * host libgcc_eh needs it to locate PT_GNU_EH_FRAME when unwinding C++
 * exceptions through this .so — returning failure here made the unwinder
 * abort the process on the first thrown exception, seen on device).
 * Fills the glibc struct dl_find_object layout with a bionic-compatible
 * link_map (l_addr, l_name, l_ld, l_next, l_prev).
 */
struct fake_link_map {
    unsigned long l_addr;
    char *l_name;
    void *l_ld;
    struct fake_link_map *l_next;
    struct fake_link_map *l_prev;
};

struct dl_find_object_out {
    unsigned long flags;
    void *addr;
    const char *soname;
    const char *path;
    struct fake_link_map *link_map;
};

struct phdr_like {
    unsigned int p_type;
    unsigned int p_flags;
    unsigned long p_offset;
    unsigned long p_vaddr;
    unsigned long p_paddr;
    unsigned long p_filesz;
    unsigned long p_memsz;
    unsigned long p_align;
};

struct phdr_info_like {
    unsigned long dlpi_addr;
    const char *dlpi_name;
    const struct phdr_like *dlpi_phdr;
    unsigned short dlpi_phnum;
};

extern int plain_dl_iterate_phdr(int (*)(void *, void *, void *), void *) __asm__("dl_iterate_phdr");

static __thread struct fake_link_map tl_link_map;

struct find_ctx {
    void *target;
    struct dl_find_object_out *out;
    int found;
};

static int find_object_cb(void *info_ptr, void *size_ptr, void *data_ptr) {
    (void) size_ptr;
    struct phdr_info_like *info = (struct phdr_info_like *) info_ptr;
    struct find_ctx *ctx = (struct find_ctx *) data_ptr;
    unsigned long target = (unsigned long) ctx->target;
    for (int i = 0; i < info->dlpi_phnum; i++) {
        const struct phdr_like *ph = &info->dlpi_phdr[i];
        if (ph->p_type != 1 /* PT_LOAD */) continue;
        unsigned long start = info->dlpi_addr + ph->p_vaddr;
        if (target >= start && target < start + ph->p_memsz) {
            tl_link_map.l_addr = info->dlpi_addr;
            tl_link_map.l_name = (char *) info->dlpi_name;
            tl_link_map.l_ld = NULL;
            tl_link_map.l_next = NULL;
            tl_link_map.l_prev = NULL;
            for (int j = 0; j < info->dlpi_phnum; j++) {
                if (info->dlpi_phdr[j].p_type == 2 /* PT_DYNAMIC */) {
                    tl_link_map.l_ld = (void *) (info->dlpi_addr + info->dlpi_phdr[j].p_vaddr);
                    break;
                }
            }
            const char *name = info->dlpi_name ? info->dlpi_name : "";
            const char *slash = strrchr(name, '/');
            ctx->out->flags = 0;
            ctx->out->addr = (void *) info->dlpi_addr;
            ctx->out->soname = slash ? slash + 1 : name;
            ctx->out->path = name;
            ctx->out->link_map = &tl_link_map;
            ctx->found = 1;
            return 1; /* stop iteration */
        }
    }
    return 0;
}

int _dl_find_object(void *result_ptr, void *address) {
    struct find_ctx ctx;
    ctx.target = address;
    ctx.out = (struct dl_find_object_out *) result_ptr;
    ctx.found = 0;
    plain_dl_iterate_phdr(find_object_cb, &ctx);
    return ctx.found ? 0 : -1;
}

char *bind_textdomain_codeset(const char *domain, const char *codeset) {
    (void) domain;
    return (char *) codeset;
}

char *bindtextdomain(const char *domain, const char *dirname) {
    (void) domain;
    return (char *) dirname;
}

char *dgettext(const char *domain, const char *msgid) {
    (void) domain;
    return (char *) msgid; /* no translations catalog in-app: identity */
}

int getentropy(void *buf, size_t len) {
    long r = syscall(SYS_getrandom, buf, len, 0);
    return r == (long) len ? 0 : -1;
}

char *secure_getenv(const char *name) {
    return getenv(name); /* app process is not setuid: plain getenv is fine */
}

/* --- round 2: locale / iconv / fortify helpers used by libstdc++ --- */

locale_t __duplocale(locale_t l) { return plain_duplocale(l); }

int __freelocale(locale_t l) {
    plain_freelocale(l);
    return 0;
}

locale_t __newlocale(int mask, const char *locale, locale_t base) {
    /* Real bionic locale: returning NULL here made libstdc++ throw
       (std::runtime_error) when initializing the classic locale. */
    return plain_newlocale(mask, locale, base);
}

int __fprintf_chk(FILE *f, int flag, const char *fmt, ...) {
    (void) flag;
    va_list ap;
    va_start(ap, fmt);
    int r = vfprintf(f, fmt, ap);
    va_end(ap);
    return r;
}

int __printf_chk(int flag, const char *fmt, ...) {
    (void) flag;
    va_list ap;
    va_start(ap, fmt);
    int r = vprintf(fmt, ap);
    va_end(ap);
    return r;
}

ssize_t __getdelim(char **lineptr, size_t *n, int delim, FILE *stream) {
    return getdelim(lineptr, n, delim, stream);
}

extern unsigned long plain_strtoul(const char *, char **, int) __asm__("strtoul");

unsigned long __isoc23_strtoul(const char *s, char **e, int b) { return plain_strtoul(s, e, b); }

int __iswctype_l(wint_t wc, wctype_t type, locale_t l) {
    return plain_iswctype_l(wc, type, l);
}

size_t __mbsrtowcs_chk(wchar_t *dst, const char **src, size_t len, mbstate_t *ps, size_t bos) {
    (void) bos;
    return mbsrtowcs(dst, src, len, ps);
}

double __strtod_l(const char *s, char **e, locale_t l) {
    return plain_strtod_l(s, e, l);
}

float __strtof_l(const char *s, char **e, locale_t l) {
    return plain_strtof_l(s, e, l);
}

wint_t __towlower_l(wint_t wc, locale_t l) {
    return plain_towlower_l(wc, l);
}

wint_t __towupper_l(wint_t wc, locale_t l) {
    return plain_towupper_l(wc, l);
}

wctype_t __wctype_l(const char *name, locale_t l) {
    return plain_wctype_l(name, l);
}

int backtrace(void **buffer, int size) {
    (void) buffer; (void) size;
    return 0;
}

void backtrace_symbols_fd(void *const *buffer, int size, int fd) {
    (void) buffer; (void) size; (void) fd;
}

char *gettext(const char *msgid) { return (char *) msgid; }

iconv_t iconv_open(const char *tocode, const char *fromcode) {
    (void) tocode; (void) fromcode;
    return (iconv_t) -1;
}

size_t iconv(iconv_t cd, char **inbuf, size_t *inbytesleft, char **outbuf, size_t *outbytesleft) {
    (void) cd; (void) inbuf; (void) inbytesleft; (void) outbuf; (void) outbytesleft;
    return (size_t) -1;
}

int iconv_close(iconv_t cd) {
    (void) cd;
    return 0;
}

/* --- round 3: symbols referenced by ggml objects compiled on glibc --- */

int __isoc23_sscanf(const char *s, const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    int r = plain_vsscanf(s, fmt, ap);
    va_end(ap);
    return r;
}

extern unsigned long long plain_strtoull(const char *, char **, int) __asm__("strtoull");

unsigned long long __isoc23_strtoull(const char *s, char **e, int b) {
    return plain_strtoull(s, e, b);
}

int getcpu(unsigned *cpu, unsigned *node, void *tcache) {
    (void) tcache;
    if (cpu) *cpu = 0;
    if (node) *node = 0;
    return 0;
}

int pthread_getaffinity_np(pthread_t thread, size_t cpusetsize, cpu_set_t *cpuset) {
    (void) thread; (void) cpusetsize; (void) cpuset;
    return ENOSYS; /* ggml falls back to unpinned threads */
}

int pthread_setaffinity_np(pthread_t thread, size_t cpusetsize, const cpu_set_t *cpuset) {
    (void) thread; (void) cpusetsize; (void) cpuset;
    return ENOSYS;
}
