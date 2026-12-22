#pragma once

#include <iostream>
#include <sstream>
#include <string>
#include <vector>

// A very small test harness: the core has no dependencies and neither do its tests.
namespace check {

inline int &failures() { static int n = 0; return n; }
inline int &count() { static int n = 0; return n; }

inline std::string show(const std::string &s) { return '"' + s + '"'; }
template <typename T> std::string show(const T &v) { std::ostringstream o; o << v; return o.str(); }
template <typename T> std::string show(const std::vector<T> &v)
{
    std::string out = "[";
    for (const auto &x : v) out += (out.size() > 1 ? ", " : "") + show(x);
    return out + "]";
}

inline void fail(const char *file, int line, const std::string &what)
{
    ++failures();
    std::cerr << file << ":" << line << ": " << what << "\n";
}

template <typename A, typename B> void equal(const A &a, const B &b, const char *expr, const char *file, int line)
{
    ++count();
    if (!(a == b)) fail(file, line, std::string(expr) + ": got " + show(a) + ", expected " + show(b));
}

inline int done(const char *name)
{
    std::cout << name << ": " << count() << " checks, " << failures() << " failed\n";
    return failures() == 0 ? 0 : 1;
}

} // namespace check

#define CHECK(cond) do { ++check::count(); if (!(cond)) check::fail(__FILE__, __LINE__, #cond); } while (0)
#define EQUAL(a, b) check::equal((a), (b), #a, __FILE__, __LINE__)
