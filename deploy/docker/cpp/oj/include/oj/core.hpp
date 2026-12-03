#pragma once
// 判题读写库的底层接口。JSON 的解析和生成都编译在 /opt/oj/lib/liboj.a 里（底层是 nlohmann/json），
// 这个头文件不含 JSON 代码，用户代码编译时不用再编一遍 JSON 库。
// 这一层覆盖 JSON 的全部取值（null、布尔、数字、字符串、数组、对象），以后加类型只改 io.hpp 或新加头文件，不改这里。
#include <cstddef>
#include <string>
#include <vector>

namespace oj {

// 解析后的一个 JSON 值，只读；只在读取它的那次 oj::read 里有效
class Value {
public:
    explicit Value(const void* node) : node_(node) {}

    bool is_null() const;
    bool is_bool() const;
    bool is_number() const;
    bool is_string() const;
    bool is_array() const;
    bool is_object() const;

    bool as_bool() const;
    long long as_int() const;
    double as_double() const;
    std::string as_string() const;

    std::size_t size() const;                   // 数组的长度、对象的键数
    Value operator[](std::size_t index) const;  // 数组的元素
    std::vector<std::string> keys() const;      // 对象的键，按字典序
    Value at(const std::string& key) const;     // 对象里的值

private:
    const void* node_;
};

// 生成一个 JSON 值：依次写入，最后按 nlohmann 的格式（紧凑，对象的键按字典序）打印到标准输出
class Out {
public:
    struct Impl;

    Out();
    ~Out();
    Out(const Out&) = delete;
    Out& operator=(const Out&) = delete;

    void null();
    void boolean(bool value);
    void integer(long long value);
    void number(double value);
    void string(const std::string& value);
    void begin_array();
    void end_array();
    void begin_object();
    void key(const std::string& name);  // 对象里下一个值的键
    void end_object();
    void print();

private:
    Impl* impl_;
};

// 从标准输入读一行并解析
Value read_line();

}  // namespace oj
