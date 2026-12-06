if(NOT TARGET dep::stb)
    add_library(dep_stb INTERFACE IMPORTED)
    if(AC_PATH_STB)
        set(dep_stb_PATH ${AC_PATH_STB})
    endif()
    find_path(dep_stb_INCLUDE
        NAMES stb_image.h
        PATHS ${dep_stb_PATH}
    )
    if(dep_stb_INCLUDE)
        # stb moved stb_image_resize2.h into deprecated/ while keeping the
        # source include name stable. Search both layouts so a fresh fetch of
        # master and older cached checkouts build the same way.
        target_include_directories(dep_stb INTERFACE
            $<BUILD_INTERFACE:${dep_stb_INCLUDE}>
            $<BUILD_INTERFACE:${dep_stb_INCLUDE}/deprecated>
        )
    else()
        message(STATUS "dep: stb not found, will be fetched online.")
        include(FetchContent)
        FetchContent_Declare(
            stb
            GIT_REPOSITORY https://github.com/nothings/stb.git
            GIT_TAG master
        )
        FetchContent_MakeAvailable(stb)
        target_include_directories(dep_stb INTERFACE
            $<BUILD_INTERFACE:${stb_SOURCE_DIR}>
            $<BUILD_INTERFACE:${stb_SOURCE_DIR}/deprecated>
        )
    endif()
    add_library(dep::stb ALIAS dep_stb)
endif()
