#pragma once
// C++ 类型和 JSON 的对应关系。基本类型逐个写；数组、可空值、对象由元素类型递归组合，
// 所以 vector<long long>、vector<vector<string>>、三维数组、map<string, vector<int>> 等都不用另外写。
// 用法（初始代码模板）：auto nums = oj::read<std::vector<int>>();  oj::write(answer);
#include <map>
#include <optional>
#include <string>
#include <unordered_map>
#include <vector>

#include "oj/core.hpp"

namespace oj {

template <class T> struct Codec {
    static_assert(sizeof(T) == 0, "oj::read / oj::write does not support this type");
};

template <> struct Codec<int> {
    static int from(const Value& v) { return static_cast<int>(v.as_int()); }
    static void to(Out& out, int x) { out.integer(x); }
};
template <> struct Codec<long> {
    static long from(const Value& v) { return static_cast<long>(v.as_int()); }
    static void to(Out& out, long x) { out.integer(x); }
};
template <> struct Codec<long long> {
    static long long from(const Value& v) { return v.as_int(); }
    static void to(Out& out, long long x) { out.integer(x); }
};
template <> struct Codec<float> {
    static float from(const Value& v) { return static_cast<float>(v.as_double()); }
    static void to(Out& out, float x) { out.number(x); }
};
template <> struct Codec<double> {
    static double from(const Value& v) { return v.as_double(); }
    static void to(Out& out, double x) { out.number(x); }
};
template <> struct Codec<bool> {
    static bool from(const Value& v) { return v.as_bool(); }
    static void to(Out& out, bool x) { out.boolean(x); }
};
template <> struct Codec<char> {  // 一个字符写成长度为 1 的字符串，例如 "a"
    static char from(const Value& v) {
        std::string s = v.as_string();
        return s.empty() ? '\0' : s[0];
    }
    static void to(Out& out, char x) { out.string(std::string(1, x)); }
};
template <> struct Codec<std::string> {
    static std::string from(const Value& v) { return v.as_string(); }
    static void to(Out& out, const std::string& x) { out.string(x); }
};

// 数组：逐个元素按元素类型读写
template <class T> struct Codec<std::vector<T>> {
    static std::vector<T> from(const Value& v) {
        std::size_t n = v.size();
        std::vector<T> result;
        result.reserve(n);
        for (std::size_t i = 0; i < n; ++i) result.push_back(Codec<T>::from(v[i]));
        return result;
    }
    static void to(Out& out, const std::vector<T>& xs) {
        out.begin_array();
        for (const auto& x : xs) Codec<T>::to(out, x);
        out.end_array();
    }
};

// 可空值：null 对应 std::nullopt
template <class T> struct Codec<std::optional<T>> {
    static std::optional<T> from(const Value& v) {
        if (v.is_null()) return std::nullopt;
        return Codec<T>::from(v);
    }
    static void to(Out& out, const std::optional<T>& x) {
        if (x) {
            Codec<T>::to(out, *x);
        } else {
            out.null();
        }
    }
};

// 对象：键是字符串，值按值类型读写
namespace detail {
template <class Map> struct MapCodec {
    static Map from(const Value& v) {
        Map result;
        for (const std::string& key : v.keys()) result.emplace(key, Codec<typename Map::mapped_type>::from(v.at(key)));
        return result;
    }
    static void to(Out& out, const Map& map) {
        out.begin_object();
        for (const auto& item : map) {
            out.key(item.first);
            Codec<typename Map::mapped_type>::to(out, item.second);
        }
        out.end_object();
    }
};
}  // namespace detail

template <class T> struct Codec<std::map<std::string, T>> : detail::MapCodec<std::map<std::string, T>> {};
template <class T>
struct Codec<std::unordered_map<std::string, T>> : detail::MapCodec<std::unordered_map<std::string, T>> {};

// 读一个参数（标准输入的一行）
template <class T> T read() { return Codec<T>::from(read_line()); }

// 打印答案
template <class T> void write(const T& value) {
    Out out;
    Codec<T>::to(out, value);
    out.print();
}
inline void write(const char* value) { write(std::string(value)); }

}  // namespace oj
