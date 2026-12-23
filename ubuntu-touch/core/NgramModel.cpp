#include "NgramModel.h"

#include <algorithm>
#include <limits>

namespace ckp {

namespace {

const int REST_BIGRAM = 64, REST_POOL = 32, SCAN_MATCHES = 24, TAIL_MATCHES = 12, RICH_MIN = 8, REPEAT_MAX_Q = 60;

int bucketOf(const std::string &w) { return !w.empty() && w[0] >= 'a' && w[0] <= 'z' ? w[0] - 'a' : 26; }

bool completes(const std::string &w, const std::string &prefix)
{
    return w.size() > prefix.size() && w.compare(0, prefix.size(), prefix) == 0;
}

} // namespace

std::unique_ptr<NgramModel> NgramModel::parse(const std::string &bytes, std::shared_ptr<const Dictionary> dict)
{
    std::unique_ptr<NgramModel> m(new NgramModel);
    m->m_dict = std::move(dict);
    if (!m->read(bytes)) return nullptr;
    m->buildIndexes();
    return m;
}

bool NgramModel::read(const std::string &bytes)
{
    if (bytes.size() <= 64 || bytes.compare(0, 4, "CKNG") != 0) return false;
    m_buf = bytes;
    const size_t size = m_buf.size();
    if (u16(4) != 1) return false;
    const uint32_t count = u32(8);
    if (count < 1 || count > 65000) return false;
    m_count = int(count);
    if (u32(12) != uint32_t(m_dict->size()) || u32(16) != m_dict->checksum()) return false;
    const uint32_t nExtras = u32(20), nCase = u32(24);
    const uint32_t nCtx[5] = {0, 0, u32(28), u32(36), u32(44)};
    const uint32_t nEnt[5] = {0, 0, u32(32), u32(40), u32(48)};
    size_t pos = 64;
    m_q1 = pos;
    pos += count;
    if (pos + 3 * size_t(count) > size) return false;
    m_dictIdx.resize(count);
    for (auto &d : m_dictIdx) {
        d = u8(pos) | (u8(pos + 1) << 8) | (u8(pos + 2) << 16);
        pos += 3;
    }
    for (uint32_t i = 0; i < nExtras; ++i) {
        if (pos >= size) return false;
        const size_t n = size_t(u8(pos));
        if (pos + 1 + n > size) return false;
        m_extras.push_back(m_buf.substr(pos + 1, n));
        pos += 1 + n;
    }
    for (const int d : m_dictIdx)
        if (d >= m_dict->size() + int(m_extras.size())) return false;
    m_caseKinds.assign(count, 0);
    for (uint32_t i = 0; i < nCase; ++i) {
        if (pos + 3 > size) return false;
        const int id = u16(pos);
        if (id >= m_count) return false;
        m_caseKinds[size_t(id)] = static_cast<signed char>(m_buf[pos + 2]);
        pos += 3;
    }
    const size_t keyBytes[5] = {0, 0, 2, 4, 6}, countBytes[5] = {0, 0, 2, 1, 1};
    for (int n = 2; n <= 4; ++n) {
        Order &o = m_orders[n];
        const size_t nc = nCtx[n], ne = nEnt[n], kb = keyBytes[n], cb = countBytes[n];
        if (nc > size || ne > size || pos + nc * (kb + cb) > size) return false;
        o.keys.resize(nc);
        for (size_t i = 0; i < nc; ++i) {
            int64_t v = 0;
            for (size_t s = 0; s < kb; ++s) v |= int64_t(u8(pos + i * kb + s)) << (8 * s);
            o.keys[i] = v;
        }
        pos += nc * kb;
        o.off.assign(nc + 1, 0);
        for (size_t i = 0; i < nc; ++i) o.off[i + 1] = o.off[i] + (cb == 2 ? u16(pos + 2 * i) : u8(pos + i));
        pos += nc * cb;
        if (size_t(o.off[nc]) != ne) return false;
        o.bow = pos;
        o.ws = o.bow + nc;
        o.q = o.ws + 2 * ne;
        pos = o.q + ne;
        if (pos > size) return false;
        for (size_t e = 0; e < ne; ++e)
            if (u16(o.ws + 2 * e) >= m_count) return false;
    }
    return pos == size;
}

void NgramModel::buildIndexes()
{
    std::vector<bool> inModel(size_t(m_dict->size()), false);
    m_ids.reserve(size_t(m_count) * 2);
    for (int id = 0; id < m_count; ++id) {
        const int d = m_dictIdx[size_t(id)];
        m_ids.emplace(wordAt(d), id);
        if (d >= m_dict->size()) continue;
        inModel[size_t(d)] = true;
        m_buckets[bucketOf(wordAt(d))].push_back(id);
    }
    for (int d = 0; d < m_dict->size(); ++d)
        if (!inModel[size_t(d)]) m_tails[bucketOf(wordAt(d))].push_back(d);
    m_stamp.assign(size_t(m_count), 0);
    for (int n = 2; n <= 4; ++n) m_slot[n].assign(size_t(m_count), 0);
}

const std::string &NgramModel::wordAt(int d) const
{
    return d < m_dict->size() ? m_dict->words()[size_t(d)] : m_extras[size_t(d - m_dict->size())];
}

std::string NgramModel::text(int code) const { return code >= 0 ? wordAt(m_dictIdx[size_t(code)]) : wordAt(-(code + 1)); }

int NgramModel::lookup(const std::string &token) const
{
    const auto it = m_ids.find(token);
    return it == m_ids.end() ? unk() : it->second;
}

int NgramModel::idOf(const std::string &word) const
{
    const int id = lookup(word);
    return id == unk() ? -1 : id;
}

int NgramModel::find(int order, const std::vector<int> &ctx) const
{
    const size_t used = size_t(order - 1);
    if (ctx.size() < used) return -1;
    int64_t key = 0;
    for (size_t i = ctx.size() - used; i < ctx.size(); ++i) key = (key << 16) | int64_t(ctx[i]);
    const auto &keys = m_orders[order].keys;
    const auto it = std::lower_bound(keys.begin(), keys.end(), key);
    return it != keys.end() && *it == key ? int(it - keys.begin()) : -1;
}

bool NgramModel::knows(const std::vector<int> &ctx) const { return find(2, ctx) >= 0 || find(3, ctx) >= 0 || find(4, ctx) >= 0; }

std::vector<int> NgramModel::contextOf(const U16 &before, bool atFieldStart) const
{
    U16 s = before;
    for (auto &c : s)
        if (c == 0x2019 || c == 0x2018) c = 0x27;
    const size_t n = s.size();
    const auto stop = [](char16_t c) { return isTerminal(c); };
    std::vector<int> ev;
    if (atFieldStart) ev.push_back(bos());
    size_t i = 0;
    while (i < n) {
        const char16_t c = s[i];
        if (isAsciiLetter(c)) {
            std::string token;
            size_t j = i;
            while (j < n && (isAsciiLetter(s[j]) || (s[j] == 0x27 && j + 1 < n && isAsciiLetter(s[j + 1])))) token += char(lowerUnit(s[j++]));
            ev.push_back(lookup(token));
            i = j;
        } else if (isDigit(c)) {
            size_t j = i;
            while (j < n && isDigit(s[j])) ++j;
            while (j + 1 < n && (s[j] == u'.' || s[j] == u',') && isDigit(s[j + 1])) {
                ++j;
                while (j < n && isDigit(s[j])) ++j;
            }
            ev.push_back(num());
            i = j;
        } else if (stop(c)) {
            while (i + 1 < n && stop(s[i + 1])) ++i;
            size_t k = i + 1;
            if (k < n && (s[k] == 0x22 || s[k] == 0x27 || s[k] == 0x29 || s[k] == 0x5D)) ++k;
            if (k < n && (ev.empty() || ev.back() != bos())) ev.push_back(bos());
            ++i;
        } else if (c == u',') {
            ev.push_back(comma());
            ++i;
        } else if (c == u'\n' || c == u'\r') {
            if (ev.empty() || ev.back() != bos()) ev.push_back(bos());
            ++i;
        } else {
            ++i;
        }
    }
    size_t from = ev.size();
    while (from > 0 && ev.size() - from < 3) {
        if (ev[from - 1] == unk()) break;
        --from;
        if (ev[from] == bos()) break;
    }
    return std::vector<int>(ev.begin() + long(from), ev.end());
}

std::vector<int> NgramModel::rank(const std::vector<int> &ctx, const std::string &prefix, int maxOut)
{
    std::vector<int> out;
    if (maxOut <= 0) return out;
    for (const char c : prefix)
        if (static_cast<unsigned char>(c) > 127) return out;
    if (++m_gen == 0x7FFFFF) {
        std::fill(m_stamp.begin(), m_stamp.end(), 0);
        for (int n = 2; n <= 4; ++n) std::fill(m_slot[n].begin(), m_slot[n].end(), 0);
        m_gen = 1;
    }
    const int g = m_gen;
    int at[5] = {-1, -1, find(2, ctx), find(3, ctx), find(4, ctx)};

    std::vector<int> pool;
    const auto add = [&](int w) {
        if (m_stamp[size_t(w)] == g) return;
        m_stamp[size_t(w)] = g;
        pool.push_back(w);
    };
    const auto matches = [&](int w) {
        const int d = m_dictIdx[size_t(w)];
        return d < m_dict->size() && completes(wordAt(d), prefix);
    };
    for (int n = 4; n >= 2; --n) {
        if (at[n] < 0) continue;
        const Order &o = m_orders[n];
        const int a = o.off[size_t(at[n])], b = o.off[size_t(at[n] + 1)];
        const int cap = n == 2 && prefix.empty() ? REST_BIGRAM : std::numeric_limits<int>::max();
        for (int e = a; e < b; ++e) {
            const int w = u16(o.ws + 2 * size_t(e));
            m_slot[n][size_t(w)] = (g << 8) | u8(o.q + size_t(e));
            if (e - a < cap && (prefix.empty() || matches(w))) add(w);
        }
    }
    if (prefix.empty()) {
        for (int w = 0; w < std::min(REST_POOL, m_count); ++w) add(w);
    } else {
        int found = 0;
        for (const int w : m_buckets[bucketOf(prefix)]) {
            if (found >= SCAN_MATCHES) break;
            if (matches(w)) { ++found; add(w); }
        }
    }

    int floor2 = std::numeric_limits<int>::max();
    if (at[2] >= 0) {
        const Order &o = m_orders[2];
        const int a = o.off[size_t(at[2])], b = o.off[size_t(at[2] + 1)];
        if (b - a >= RICH_MIN) floor2 = -u8(o.q + size_t(b - 1)) - 1;
    }
    std::vector<std::pair<int, int>> keys;
    keys.reserve(pool.size());
    for (const int w : pool) {
        int s = -u8(m_q1 + size_t(w));
        for (int n = 2; n <= 4; ++n) {
            if (at[n] < 0) continue;
            const int v = m_slot[n][size_t(w)];
            const int bow = static_cast<signed char>(m_buf[m_orders[n].bow + size_t(at[n])]);
            if ((v >> 8) == g) s = -(v & 0xFF);
            else s = n == 2 ? std::min(bow + s, floor2) : bow + s;
        }
        keys.emplace_back(-s, w);
    }
    std::sort(keys.begin(), keys.end());
    const int prev = ctx.empty() ? -1 : ctx.back();
    for (const auto &k : keys) {
        if (int(out.size()) >= maxOut) break;
        const int w = k.second;
        if (w == prev) {
            const int v = m_slot[2][size_t(w)];
            if (!(at[2] >= 0 && (v >> 8) == g && (v & 0xFF) <= REPEAT_MAX_Q)) continue;
        }
        out.push_back(w);
    }
    if (!prefix.empty()) {
        int taken = 0;
        for (const int d : m_tails[bucketOf(prefix)]) {
            if (int(out.size()) >= maxOut || taken >= TAIL_MATCHES) break;
            if (completes(wordAt(d), prefix)) { out.push_back(-(d + 1)); ++taken; }
        }
    }
    return out;
}

} // namespace ckp
