#include <cstddef>
#include <expected>
#include <kanariv/media/source.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>
#include <memory>
#include <string>
#include <string_view>
#include <utility>
#include <utils/path_utf8.hpp>

#if defined(_WIN32)
#include <io.h>
#else
#include <unistd.h>
#endif

namespace kanariv::media {

namespace {

void closeDescriptor(int fd) noexcept {
#if defined(_WIN32)
    (void)_close(fd);
#else
    (void)::close(fd);
#endif
}

} // namespace

// `path::string()` converts to the Windows ANSI code page and throws for names
// it cannot represent. Display names (and anything later handed to FFmpeg) must
// be UTF-8, matching the scan path; FFmpeg interprets narrow paths as UTF-8 on
// Windows. See utils::detail::pathToUtf8.
PathSource::PathSource(std::filesystem::path path)
    : path_(std::move(path)), displayName_(kanariv::utils::detail::pathToUtf8(path_)) {}

Transport PathSource::kind() const noexcept {
    return Transport::path;
}

std::string_view PathSource::displayName() const noexcept {
    return displayName_;
}

bool PathSource::seekable() const noexcept {
    return true;
}

kanariv::utils::Expected<std::unique_ptr<Reader>> PathSource::open() {
    return FileReader::open(path_);
}

const std::filesystem::path& PathSource::path() const noexcept {
    return path_;
}

DescriptorSource::DescriptorSource(FileDescriptor descriptor, std::string displayName)
    : descriptor_(descriptor),
      displayName_(displayName.empty() ? "descriptor:" + std::to_string(descriptor.value)
                                       : std::move(displayName)) {}

DescriptorSource::DescriptorSource(DescriptorSource&& other) noexcept
    : descriptor_(other.descriptor_), displayName_(std::move(other.displayName_)),
      consumed_(other.consumed_) {
    other.descriptor_.value = -1;
    other.descriptor_.closeOnDestroy = false;
    other.consumed_ = true;
}

DescriptorSource& DescriptorSource::operator=(DescriptorSource&& other) noexcept {
    if (this != &other) {
        if (!consumed_ && descriptor_.closeOnDestroy && descriptor_.value >= 0)
            closeDescriptor(descriptor_.value);
        descriptor_ = other.descriptor_;
        displayName_ = std::move(other.displayName_);
        consumed_ = other.consumed_;
        other.descriptor_.value = -1;
        other.descriptor_.closeOnDestroy = false;
        other.consumed_ = true;
    }
    return *this;
}

DescriptorSource::~DescriptorSource() {
    if (!consumed_ && descriptor_.closeOnDestroy && descriptor_.value >= 0)
        closeDescriptor(descriptor_.value);
}

Transport DescriptorSource::kind() const noexcept {
    return Transport::descriptor;
}

std::string_view DescriptorSource::displayName() const noexcept {
    return displayName_;
}

bool DescriptorSource::seekable() const noexcept {
    return descriptor_.seekable;
}

kanariv::utils::Expected<std::unique_ptr<Reader>> DescriptorSource::open() {
    if (consumed_) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::State, std::string_view("source already opened")));
    }
    auto reader = DescriptorReader::open(descriptor_);
    if (!reader)
        return std::unexpected(reader.error());
    consumed_ = true;
    descriptor_.value = -1;
    descriptor_.closeOnDestroy = false;
    return reader;
}

bool DescriptorSource::consumed() const noexcept {
    return consumed_;
}

MemorySource::MemorySource(std::span<const std::byte> data, std::string displayName)
    : data_(data.begin(), data.end()),
      displayName_(displayName.empty() ? "memory" : std::move(displayName)) {}

MemorySource::MemorySource(std::vector<std::byte> data, std::string displayName)
    : data_(std::move(data)),
      displayName_(displayName.empty() ? "memory" : std::move(displayName)) {}

Transport MemorySource::kind() const noexcept {
    return Transport::memory;
}

std::string_view MemorySource::displayName() const noexcept {
    return displayName_;
}

bool MemorySource::seekable() const noexcept {
    return true;
}

kanariv::utils::Expected<std::unique_ptr<Reader>> MemorySource::open() {
    return MemoryReader::open(data_);
}

} // namespace kanariv::media
