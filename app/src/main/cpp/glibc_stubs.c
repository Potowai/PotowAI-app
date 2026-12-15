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
    (void) item; (void) locale;
    static char empty[] = "";
    return empty;
}

int __strcoll_l(const char *a, const char *b, locale_t l) {
    (void) l;
    return strcoll(a, b);
}

size_t __strftime_l(char *buf, size_t max, const char *fmt, const struct tm *tm, locale_t l) {
    (void) l;
    return strftime(buf, max, fmt, tm);
}

size_t __strxfrm_l(char *dest, const char *src, size_t n, locale_t l) {
    (void) l;
    return strxfrm(dest, src, n);
}

locale_t __uselocale(locale_t nl) {
    (void) nl; /* paired no-op: the _l forwards above use the C locale */
    return (locale_t) 0;
}

int __wcscoll_l(const wchar_t *a, const wchar_t *b, locale_t l) {
    (void) l;
    return wcscoll(a, b);
}

size_t __wcsftime_l(wchar_t *buf, size_t max, const wchar_t *fmt, const struct tm *tm, locale_t l) {
    (void) l;
    return wcsftime(buf, max, fmt, tm);
}

size_t __wcsxfrm_l(wchar_t *dest, const wchar_t *src, size_t n, locale_t l) {
    (void) l;
    return wcsxfrm(dest, src, n);
}

wchar_t *__wmemcpy_chk(wchar_t *d, const wchar_t *s, size_t n, size_t bos) {
    (void) bos;
    return wmemcpy(d, s, n);
}

wchar_t *__wmemset_chk(wchar_t *d, wchar_t c, size_t n, size_t bos) {
    (void) bos;
    return wmemset(d, c, n);
}

struct dl_find_object;

int _dl_find_object(struct dl_find_object *result, void *address) {
    (void) result; (void) address;
    return -1; /* libgcc unwind falls back to dl_iterate_phdr */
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

locale_t __duplocale(locale_t l) { return l; }

int __freelocale(locale_t l) {
    (void) l;
    return 0;
}

locale_t __newlocale(int mask, const char *locale, locale_t base) {
    (void) mask; (void) locale; (void) base;
    /* The _l forwards below ignore the handle (C locale throughout), and
       llama/ggml never construct named std::locale facets that would
       dereference it. Returning NULL keeps that contract consistent. */
    return (locale_t) 0;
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
    (void) l;
    return iswctype(wc, type);
}

size_t __mbsrtowcs_chk(wchar_t *dst, const char **src, size_t len, mbstate_t *ps, size_t bos) {
    (void) bos;
    return mbsrtowcs(dst, src, len, ps);
}

double __strtod_l(const char *s, char **e, locale_t l) {
    (void) l;
    return strtod(s, e);
}

float __strtof_l(const char *s, char **e, locale_t l) {
    (void) l;
    return strtof(s, e);
}

wint_t __towlower_l(wint_t wc, locale_t l) {
    (void) l;
    return towlower(wc);
}

wint_t __towupper_l(wint_t wc, locale_t l) {
    (void) l;
    return towupper(wc);
}

wctype_t __wctype_l(const char *name, locale_t l) {
    (void) l;
    return wctype(name);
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
