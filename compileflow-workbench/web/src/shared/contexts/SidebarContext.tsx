import React, { createContext, useCallback, useContext, useState } from 'react'

interface SidebarContextType {
  isCollapsed: boolean
  sidebarWidth: number
  toggleCollapse: () => void
}

const SidebarContext = createContext<SidebarContextType | undefined>(undefined)

export const SidebarProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [isCollapsed, setIsCollapsed] = useState(false)

  const toggleCollapse = useCallback(() => {
    setIsCollapsed((prev) => !prev)
  }, [])

  const sidebarWidth = isCollapsed ? 64 : 212

  return (
    <SidebarContext.Provider
      value={{
        isCollapsed,
        sidebarWidth,
        toggleCollapse,
      }}
    >
      {children}
    </SidebarContext.Provider>
  )
}

export const useSidebar = (): SidebarContextType => {
  const context = useContext(SidebarContext)
  if (!context) {
    throw new Error('useSidebar must be used within SidebarProvider')
  }
  return context
}
