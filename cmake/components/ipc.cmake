# ipc.cmake -- kanariv::ipc (IPC command/result/protocol)

set(KANARIV_IPC_MODULE_SOURCES
  modules/kanariv/ipc.cppm
  modules/kanariv/ipc/command.cppm
  modules/kanariv/ipc/result.cppm
  modules/kanariv/ipc/protocol.cppm
  modules/kanariv/ipc/client.cppm
)
set(KANARIV_IPC_SOURCES
  src/ipc/protocol.cpp
  src/ipc/protocol_common.cpp
  src/ipc/command_json.cpp
  src/ipc/result_json.cpp
  src/ipc/ipc_client.cpp
  src/ipc/client_impl.cpp
)
kanariv_add_component(ipc SOURCES ${KANARIV_IPC_SOURCES} MODULE_SOURCES ${KANARIV_IPC_MODULE_SOURCES} DEPS kanariv::types kanariv::utils kanariv::config Threads::Threads)
ca_set_module_warnings(ipc)
if(KANARIV_BUILD_SHARED)
  kanariv_add_shared_variant(ipc)
endif()
