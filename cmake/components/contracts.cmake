# contracts.cmake -- backend-neutral component contracts.
set(KANARIV_CONTRACTS_MODULE_SOURCES
  modules/kanariv/contracts.cppm
  modules/kanariv/contracts/storage.cppm
)
kanariv_add_header_component(contracts
  MODULE_SOURCES ${KANARIV_CONTRACTS_MODULE_SOURCES}
  DEPS kanariv::types kanariv::utils)
