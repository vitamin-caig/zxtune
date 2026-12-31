#pragma once

#include "module/players/factory.h"

namespace Module::AdPlug
{
  ExternalParsingFactory::Ptr CreateCmfFactory();
  ExternalParsingFactory::Ptr CreateMacsOperaFactory();
  ExternalParsingFactory::Ptr CreateRawFactory();
  ExternalParsingFactory::Ptr CreateRadFactory();
  ExternalParsingFactory::Ptr CreateAmdFactory();
  ExternalParsingFactory::Ptr CreateSa2Factory();
  ExternalParsingFactory::Ptr CreateA2mFactory();
}  // namespace Module::AdPlug
