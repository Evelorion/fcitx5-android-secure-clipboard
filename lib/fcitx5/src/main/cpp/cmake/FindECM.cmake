if(DEFINED ENV{ECM_DIR} AND EXISTS "$ENV{ECM_DIR}/../modules")
    get_filename_component(_ECM_ROOT "$ENV{ECM_DIR}/.." ABSOLUTE)
elseif(CMAKE_HOST_WIN32 AND EXISTS "C:/msys64/ucrt64/share/ECM/modules")
    set(_ECM_ROOT "C:/msys64/ucrt64/share/ECM")
elseif(CMAKE_HOST_APPLE)
    if(CMAKE_HOST_SYSTEM_PROCESSOR STREQUAL "arm64")
        set(_ECM_ROOT "/opt/homebrew/share/ECM")
    else()
        set(_ECM_ROOT "/usr/local/share/ECM")
    endif()
else()
    set(_ECM_ROOT "/usr/share/ECM")
endif()

if(EXISTS "${_ECM_ROOT}/modules")
    set(ECM_FOUND TRUE)
    set(ECM_VERSION "6.0.0")
    set(ECM_MODULE_DIR "${_ECM_ROOT}/modules")
    set(ECM_FIND_MODULE_DIR "${_ECM_ROOT}/find-modules" "${_ECM_ROOT}/modules")
    set(ECM_KDE_MODULE_DIR "${_ECM_ROOT}/kde-modules" "${_ECM_ROOT}/modules")
    set(ECM_MODULE_PATH "${ECM_MODULE_DIR}" "${ECM_FIND_MODULE_DIR}" "${ECM_KDE_MODULE_DIR}")
else()
    find_package(ECM REQUIRED CONFIG NO_CMAKE_FIND_ROOT_PATH)
endif()

include(FindPackageHandleStandardArgs)
find_package_handle_standard_args(ECM
    FOUND_VAR ECM_FOUND
    REQUIRED_VARS ECM_MODULE_PATH
    VERSION_VAR ECM_VERSION
)
