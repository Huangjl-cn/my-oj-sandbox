// liboj.a：判题读写库的实现，构建镜像时编译一次。用户代码只包含 oj/*.hpp，不再每次编译 nlohmann/json。
#include <iostream>
#include <nlohmann/json.hpp>
#include <string>
#include <vector>

#include "oj/core.hpp"

using nlohmann::json;

namespace oj {
namespace {

const json& node(const void* pointer) { return *static_cast<const json*>(pointer); }

json current;  // 当前读到的这一行

}  // namespace

bool Value::is_null() const { return node(node_).is_null(); }
bool Value::is_bool() const { return node(node_).is_boolean(); }
bool Value::is_number() const { return node(node_).is_number(); }
bool Value::is_string() const { return node(node_).is_string(); }
bool Value::is_array() const { return node(node_).is_array(); }
bool Value::is_object() const { return node(node_).is_object(); }

bool Value::as_bool() const { return node(node_).get<bool>(); }

long long Value::as_int() const { return node(node_).get<long long>(); }

double Value::as_double() const { return node(node_).get<double>(); }
std::string Value::as_string() const { return node(node_).get<std::string>(); }

std::size_t Value::size() const {
    const json& value = node(node_);
    if (value.is_object()) return value.size();
    return value.get_ref<const json::array_t&>().size();  // 不是数组时报类型错误
}

Value Value::operator[](std::size_t index) const { return Value(&node(node_).at(index)); }

std::vector<std::string> Value::keys() const {
    std::vector<std::string> result;
    for (const auto& item : node(node_).get_ref<const json::object_t&>()) result.push_back(item.first);
    return result;
}

Value Value::at(const std::string& key) const { return Value(&node(node_).at(key)); }

struct Out::Impl {
    json root;
    std::vector<json*> open;  // 还没结束的数组和对象
    std::string key;          // 对象里下一个值的键
};

namespace {

// 下一个值放的位置
json* slot(Out::Impl& out) {
    if (out.open.empty()) return &out.root;
    json& parent = *out.open.back();
    if (parent.is_object()) return &parent[out.key];
    parent.push_back(nullptr);
    return &parent.back();
}

}  // namespace

Out::Out() : impl_(new Impl) {}
Out::~Out() { delete impl_; }

void Out::null() { *slot(*impl_) = nullptr; }
void Out::boolean(bool value) { *slot(*impl_) = value; }
void Out::integer(long long value) { *slot(*impl_) = value; }
void Out::number(double value) { *slot(*impl_) = value; }
void Out::string(const std::string& value) { *slot(*impl_) = value; }

void Out::begin_array() {
    json* place = slot(*impl_);
    *place = json::array();
    impl_->open.push_back(place);
}

void Out::end_array() { impl_->open.pop_back(); }

void Out::begin_object() {
    json* place = slot(*impl_);
    *place = json::object();
    impl_->open.push_back(place);
}

void Out::key(const std::string& name) { impl_->key = name; }
void Out::end_object() { impl_->open.pop_back(); }
void Out::print() { std::cout << impl_->root.dump(); }

Value read_line() {
    std::string line;
    std::getline(std::cin, line);
    current = json::parse(line);
    return Value(&current);
}

}  // namespace oj
