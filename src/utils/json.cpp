#include <cstddef>
#include <cstdint>
#include <exception>
#include <expected>
#include <iterator>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/json.hpp>
#include <kanariv/utils/status_format.hpp>
#include <limits>
#include <memory>
#include <nlohmann/json.hpp>
#include <string>
#include <string_view>

#include "nlohmann/json_fwd.hpp"

namespace kanariv::utils {

struct Json::Impl {
    nlohmann::ordered_json v = nlohmann::ordered_json(nullptr);
};

namespace {

[[noreturn]] void throwJson(const std::string& what) {
    throw JsonError(what);
}

/// True when no container nests deeper than @p maxDepth. Brackets inside
/// strings are ignored (with backslash escapes), so this is a pure structural
/// pre-scan: it never allocates and cannot itself overflow the stack.
bool nestingWithinLimit(std::string_view text, std::size_t maxDepth) noexcept {
    std::size_t depth = 0;
    bool inString = false;
    bool escaped = false;
    for (const char ch : text) {
        if (inString) {
            if (escaped)
                escaped = false;
            else if (ch == '\\')
                escaped = true;
            else if (ch == '"')
                inString = false;
            continue;
        }
        if (ch == '"')
            inString = true;
        else if (ch == '[' || ch == '{') {
            if (++depth > maxDepth)
                return false;
        } else if ((ch == ']' || ch == '}') && depth > 0)
            --depth;
    }
    return true;
}

} // namespace

Json::Impl& Json::resolveImpl(Json* owner, [[maybe_unused]] std::string_view key, std::size_t index,
                              bool byIndex) {
    if (!owner)
        throwJson("json: null reference");
    // Mutable access materialises storage: a moved-from Json has a null pimpl
    // and writes to it must work like writes to an empty/null value.
    if (!owner->impl_)
        owner->impl_ = std::make_unique<Impl>();
    auto& impl = *owner->impl_;
    auto& v = impl.v;
    if (byIndex) {
        if (!v.is_array() || index >= v.size())
            throwJson("json: array index out of range");
        return impl;
    }
    if (v.is_null())
        v = nlohmann::ordered_json::object();
    if (!v.is_object())
        throwJson("json: key access on non-object");
    return impl;
}

const Json::Impl& Json::resolveConstImpl(const Json* owner, std::string_view key, std::size_t index,
                                         bool byIndex) {
    if (!owner || !owner->impl_)
        throwJson("json: null reference");
    const auto& impl = *owner->impl_;
    const auto& v = impl.v;
    if (byIndex) {
        if (!v.is_array() || index >= v.size())
            throwJson("json: array index out of range");
        return impl;
    }
    if (!v.is_object() || !v.contains(std::string(key)))
        throwJson("json: missing key");
    return impl;
}

// Slot selection after resolveImpl/resolveConstImpl validated shape.
// A befriended file-local struct so no backend type appears in any header
// declaration; Json/JsonRef members call through it.
struct JsonSlots {
    static nlohmann::ordered_json& mut(Json::Impl& impl, std::string_view key, std::size_t index,
                                       bool byIndex) {
        auto& v = impl.v;
        if (byIndex)
            return v.at(index);
        return v[std::string(key)];
    }
    static const nlohmann::ordered_json& get(const Json::Impl& impl, std::string_view key,
                                             std::size_t index, bool byIndex) {
        const auto& v = impl.v;
        if (byIndex)
            return v.at(index);
        return v.at(std::string(key));
    }
};

Json::Json() : impl_(std::make_unique<Impl>()) {}
Json::~Json() = default;

void Json::ensureImpl() {
    if (!impl_)
        impl_ = std::make_unique<Impl>();
}

// Copy operations allocate, so they may not live in a noexcept move. Instead
// they treat a null source pimpl (moved-from Json) as a JSON null value.
Json::Json(const Json& other) : impl_(std::make_unique<Impl>()) {
    if (other.impl_)
        impl_->v = other.impl_->v;
}
Json& Json::operator=(const Json& other) {
    if (this != &other) {
        ensureImpl();
        impl_->v = other.impl_ ? other.impl_->v : nlohmann::ordered_json(nullptr);
    }
    return *this;
}
Json::Json(Json&& other) noexcept = default;
Json& Json::operator=(Json&& other) noexcept = default;

Json& Json::operator=(std::string_view v) {
    ensureImpl();
    impl_->v = std::string(v);
    return *this;
}

Json& Json::operator=(const char* v) {
    ensureImpl();
    impl_->v = v ? std::string(v) : std::string();
    return *this;
}

Json& Json::operator=(bool v) {
    ensureImpl();
    impl_->v = v;
    return *this;
}

Json& Json::operator=(std::nullptr_t) {
    ensureImpl();
    impl_->v = nullptr;
    return *this;
}

void Json::assignInt(int64_t v) {
    ensureImpl();
    impl_->v = v;
}

void Json::assignUInt(uint64_t v) {
    ensureImpl();
    impl_->v = v;
}

void Json::assignDouble(double v) {
    ensureImpl();
    impl_->v = v;
}

bool Json::erase(std::string_view key) {
    if (!impl_ || !impl_->v.is_object())
        return false;
    return impl_->v.erase(std::string(key)) > 0;
}

Json Json::object() {
    Json j;
    j.impl_->v = nlohmann::ordered_json::object();
    return j;
}

Json Json::array() {
    Json j;
    j.impl_->v = nlohmann::ordered_json::array();
    return j;
}

Json Json::parse(std::string_view text) {
    if (!nestingWithinLimit(text, jsonMaxDepth))
        throwJson("json parse: nesting deeper than " + std::to_string(jsonMaxDepth) + " levels");
    try {
        Json j;
        j.impl_->v = nlohmann::ordered_json::parse(text.begin(), text.end());
        return j;
    } catch (const nlohmann::json::exception& e) {
        throwJson(std::string("json parse: ") + e.what());
    }
}

kanariv::utils::Expected<Json> Json::tryParse(std::string_view text) {
    try {
        return parse(text);
    } catch (const JsonError& e) {
        return std::unexpected{makeError(StatusCode::Corrupt, e.what())};
    } catch (const std::exception& e) {
        return std::unexpected{makeError(StatusCode::Corrupt, e.what())};
    }
}

std::string Json::dump(int indent) const {
    if (!impl_)
        return "null";
    try {
        if (indent < 0)
            return impl_->v.dump();
        return impl_->v.dump(indent);
    } catch (const nlohmann::json::exception& e) {
        throwJson(std::string("json dump: ") + e.what());
    }
}

bool Json::isObject() const noexcept {
    return impl_ && impl_->v.is_object();
}
bool Json::isArray() const noexcept {
    return impl_ && impl_->v.is_array();
}
bool Json::isString() const noexcept {
    return impl_ && impl_->v.is_string();
}
bool Json::isNumber() const noexcept {
    return impl_ && impl_->v.is_number();
}
bool Json::isInteger() const noexcept {
    return impl_ && impl_->v.is_number_integer();
}
bool Json::isUnsigned() const noexcept {
    return impl_ && impl_->v.is_number_unsigned();
}
bool Json::isBoolean() const noexcept {
    return impl_ && impl_->v.is_boolean();
}
bool Json::isNull() const noexcept {
    return !impl_ || impl_->v.is_null();
}

bool Json::contains(std::string_view key) const {
    if (!impl_ || !impl_->v.is_object())
        return false;
    return impl_->v.contains(std::string(key));
}

std::size_t Json::size() const noexcept {
    if (!impl_)
        return 0;
    return impl_->v.size();
}

JsonRef Json::operator[](std::string_view key) & {
    return JsonRef(this, key);
}

JsonRef Json::operator[](std::size_t index) & {
    return JsonRef(this, index);
}

Json Json::operator[](std::size_t index) const& {
    auto res = at(index);
    if (!res)
        throwJson(res.error().message);
    return std::move(*res);
}

Json Json::operator[](std::string_view key) const& {
    Json out;
    out.impl_->v = JsonSlots::get(resolveConstImpl(this, key, 0, false), key, 0, false);
    return out;
}

kanariv::utils::Expected<Json> Json::at(std::string_view key) const {
    try {
        Json out;
        out.impl_->v = JsonSlots::get(resolveConstImpl(this, key, 0, false), key, 0, false);
        return out;
    } catch (const std::exception& e) {
        return std::unexpected{makeError(StatusCode::Corrupt, e.what())};
    }
}

kanariv::utils::Expected<Json> Json::at(std::size_t index) const {
    try {
        Json out;
        out.impl_->v = JsonSlots::get(resolveConstImpl(this, {}, index, true), {}, index, true);
        return out;
    } catch (const std::exception& e) {
        return std::unexpected{makeError(StatusCode::Corrupt, e.what())};
    }
}

kanariv::utils::Expected<std::string> Json::keyAt(std::size_t index) const {
    try {
        if (!impl_ || !impl_->v.is_object() || index >= impl_->v.size())
            throwJson("json: key index out of range");
        auto it = impl_->v.begin();
        std::advance(it, static_cast<std::ptrdiff_t>(index));
        return it.key();
    } catch (const std::exception& e) {
        return std::unexpected{makeError(StatusCode::Corrupt, e.what())};
    }
}

std::string Json::getString() const {
    if (!impl_ || !impl_->v.is_string())
        throwJson("json: not a string");
    return impl_->v.get<std::string>();
}

bool Json::getBool() const {
    if (!impl_ || !impl_->v.is_boolean())
        throwJson("json: not a boolean");
    return impl_->v.get<bool>();
}

int64_t Json::getInt64() const {
    if (!impl_)
        throwJson("json: null value");
    const auto& v = impl_->v;
    if (v.is_number_unsigned()) {
        auto u = v.get<uint64_t>();
        if (u > static_cast<uint64_t>(std::numeric_limits<int64_t>::max()))
            throwJson("json: unsigned out of int64 range");
        return static_cast<int64_t>(u);
    }
    if (v.is_number_integer())
        return v.get<int64_t>();
    if (v.is_number_float()) {
        const double d = v.get<double>();
        if (!std::isfinite(d) || d < -9223372036854775808.0 || d >= 9223372036854775808.0)
            throwJson("json: float out of int64 range");
        return static_cast<int64_t>(d);
    }
    throwJson("json: not a number");
}

uint64_t Json::getUInt64() const {
    if (!impl_)
        throwJson("json: null value");
    const auto& v = impl_->v;
    if (v.is_number_unsigned())
        return v.get<uint64_t>();
    if (v.is_number_integer()) {
        auto s = v.get<int64_t>();
        if (s < 0)
            throwJson("json: negative out of uint64 range");
        return static_cast<uint64_t>(s);
    }
    if (v.is_number_float()) {
        const double d = v.get<double>();
        if (!std::isfinite(d) || d < 0.0 || d >= 18446744073709551616.0)
            throwJson("json: float out of uint64 range");
        return static_cast<uint64_t>(d);
    }
    throwJson("json: not a number");
}

double Json::getDouble() const {
    if (!impl_)
        throwJson("json: null value");
    const auto& v = impl_->v;
    if (v.is_number_float())
        return v.get<double>();
    if (v.is_number_unsigned())
        return static_cast<double>(v.get<uint64_t>());
    if (v.is_number_integer())
        return static_cast<double>(v.get<int64_t>());
    throwJson("json: not a number");
}

JsonRef::JsonRef(Json* owner, std::string_view key) : owner_(owner), key_(key), byIndex_(false) {}
JsonRef::JsonRef(Json* owner, std::size_t index) : owner_(owner), index_(index), byIndex_(true) {}

JsonRef& JsonRef::operator=(const Json& v) {
    JsonSlots::mut(Json::resolveImpl(owner_, key_, index_, byIndex_), key_, index_, byIndex_) =
        v.impl_ ? v.impl_->v : nlohmann::ordered_json(nullptr);
    return *this;
}

JsonRef& JsonRef::operator=(std::string_view v) {
    JsonSlots::mut(Json::resolveImpl(owner_, key_, index_, byIndex_), key_, index_, byIndex_) =
        std::string(v);
    return *this;
}

JsonRef& JsonRef::operator=(const char* v) {
    JsonSlots::mut(Json::resolveImpl(owner_, key_, index_, byIndex_), key_, index_, byIndex_) =
        v ? std::string(v) : std::string();
    return *this;
}

JsonRef& JsonRef::operator=(bool v) {
    JsonSlots::mut(Json::resolveImpl(owner_, key_, index_, byIndex_), key_, index_, byIndex_) = v;
    return *this;
}

JsonRef& JsonRef::operator=(std::nullptr_t) {
    JsonSlots::mut(Json::resolveImpl(owner_, key_, index_, byIndex_), key_, index_, byIndex_) =
        nullptr;
    return *this;
}

void JsonRef::assignInt(int64_t v) {
    JsonSlots::mut(Json::resolveImpl(owner_, key_, index_, byIndex_), key_, index_, byIndex_) = v;
}

void JsonRef::assignUInt(uint64_t v) {
    JsonSlots::mut(Json::resolveImpl(owner_, key_, index_, byIndex_), key_, index_, byIndex_) = v;
}

void JsonRef::assignDouble(double v) {
    JsonSlots::mut(Json::resolveImpl(owner_, key_, index_, byIndex_), key_, index_, byIndex_) = v;
}

void JsonRef::push_back(const Json& v) {
    if (!owner_ || !owner_->impl_)
        throwJson("json: null reference");
    auto& dst =
        JsonSlots::mut(Json::resolveImpl(owner_, key_, index_, byIndex_), key_, index_, byIndex_);
    if (!dst.is_array())
        throwJson("json: push_back on non-array");
    dst.push_back(v.impl_ ? v.impl_->v : nlohmann::ordered_json(nullptr));
}

Json JsonRef::snapshot() const {
    Json out;
    out.impl_->v = JsonSlots::get(Json::resolveConstImpl(owner_, key_, index_, byIndex_), key_,
                                  index_, byIndex_);
    return out;
}

} // namespace kanariv::utils
